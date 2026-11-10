# ADR-0036: 实例文件传输接缝（路由与执行分离）

| 字段 | 值 |
|------|----|
| 状态 | Accepted |
| 日期 | 2026-11-09 |
| 决策者 | User（架构评审 2026-11-07 票 06 实施） |
| 关联 | [ADR-0033](0033-container-identity.md)（容器身份，路由解析依赖）、[ADR-0002](0002-main-app-plugin-scope-isolation.md) |
| Supersedes | 无 |

## 背景（Context）

`InstanceFileServiceImpl` 是实例文件管理的唯一实现，783 行、21 个公开操作。它用
`route.isNative()` 布尔分支在 **22 个地方**回答「我在哪种传输上」：

```java
public String readTextFile(long instanceId, String relativePath, Charset charset) {
    FileRoute route = resolveRoute(instanceId, relativePath);
    if (route.isNative()) {
        return fileAccessService.readTextFile(route.hostId, route.resolvedPath, charset);
    }
    return dockerReadTextFile(route, charset);
}
```

每个操作都要先把这段抄一遍，`docker exec` / `docker cp` 字面量散落在 **24 处**。

这是一条已经划对的 seam 没有跟随分叉：`AbstractInstanceFileService.FileRoute` 已经把
「这个路径归谁」算好了（`nativeRoute` / `dockerRoute` 两个工厂 + `isNative()`），
但执行侧没有接住它，而是让每个方法自己再判断一次。

后果：新增一种运行时（比如未来的非 Docker 容器）意味着再乘一遍分支。

## 决策（Decision）

### 决策 1：按路由选传输，分支收在唯一一处

```java
private InstanceFileTransport transportOf(FileRoute route) {
    return route.isNative() ? hostTransport() : containerTransport();
}
```

21 个操作全部退化为两行：算路由 → 交给传输。

### 决策 2：两个实现，命令字面量只落在容器实现里

| 实现 | 职责 | 关键约束 |
|---|---|---|
| `HostFileTransport` | 委托 `FileAccessService` | **不出现任何 docker 命令** |
| `ContainerFileTransport` | `docker exec` / `docker cp` | **全仓库唯一出现这两类字面量的类**（文件读写范畴） |

容器实现的三个技巧集中在这里，不再散落：

1. 读文本走 `base64 -w0`，避免字符集在 SSH 传输中损坏
2. 大内容写走「SFTP 到宿主临时文件 → `docker cp` 进容器」，避免 `Argument list too long`
3. 取字节范围走 `tail -c | dd | base64`（容器内没有随机访问 API）

### 决策 3：跨传输操作在路由层拒绝

`moveFile` / `copyFile` / `copyDirectory` 需要两条路由。它们在调用传输**之前**
检查 `isNative()` 是否一致，不一致直接抛 `UnsupportedOperationException`。
这条判断留在服务层而不是传输层，因为它关于「两个路由的关系」，与具体传输无关。

### 决策 4：`executeDockerCommand` 保留，但委托给容器传输

SDK 抽象方法 `AbstractInstanceFileService.executeDockerCommand(route, cmd)` 被
Archive 导入和 Patch 安装复用。它保留在服务层（签名是 SDK 契约），
实现改为 `containerTransport().execInContainerCommand(...)`——这样 `docker exec`
字面量仍然只有一处。

### 决策 5：传输实现在服务内惰性创建，不做 Spring bean

两个传输只依赖服务已有的 `fileAccessService` / `remoteHost`，是无状态委派对象。
为一个「按路由二选一」引入工厂或两个 `@Component` 是过度设计。

## 后果（Consequences）

**收益**

- `InstanceFileServiceImpl` **783 → 427 行**（-356），`isNative()` 分支 **22 → 2**（其中 1 处是注释）
- `docker exec` / `docker cp` 在文件读写范畴只出现在 `ContainerFileTransport`
- 新增运行时 = 新增一个 `InstanceFileTransport` 实现，现有 21 个操作零改动

**代价**

- 多了一层间接（服务 → 接口 → 实现）。对 21 个操作来说是值得的：
  改造前每个操作都自带一份分支。
- `ContainerFileTransport` 里的 `parseLsOutput` / `parseFindOutput` 是解析逻辑，
  严格说不是「传输」。但它们只服务于容器（宿主有 `FileAccessService` 提供的结构化结果），
  放这里比留在服务里更合适。

## 验证

- `InstanceFileServiceImplTest` **23 例**全绿（含原生 docker 命令形状断言）
- `ContainerFileTransportTest` **7 例**新增：只走 docker 命令、宿主 API 零调用、
  `find -printf` 优先 / `ls -la` 回退、`rm -rf` 语义、临时文件中转、非法算法拒绝
- `core` 全量 **912 例 0 失败**
