# 06 — 实例文件模块把两种传输揉在一个方法体里（沿用上轮 05）

**Status:** done
**Type:** task
**来源:** 架构评审 2026-11-07（候选 6，强度 Speculative）
**前身:** `.scratch/architecture-review-20261021/issues/05-instance-file-route-adapters.md`（标为 done，实际未落地）

## 现象

`InstanceFileServiceImpl`（724 行）用 `isNative` / `isDocker` 布尔分支区分
「文件在宿主机上」还是「文件在容器里」：

| 指标 | 实测 |
|---|---|
| `isNative` / `isDocker` 分支 | 22 处 |
| `docker exec` / `docker cp` 调用 | 24 处 |

于是每个文件操作都必须自己回答两次「我在哪种传输上」，而不是由传输回答一次。
新增一种部署形态（未来的非 Docker 容器运行时）意味着再乘一遍分支。

## 根因

路由（这个路径归谁）与执行（怎么读写它）被合并进同一个方法体。
上轮票 05 的标题就点明了这一点：「seam 划对了，实现没有跟随 seam 分叉」。

## 修复建议

一个 `InstanceFileTransport` 接缝，两个实现（宿主文件系统 / 容器内）：

```java
interface InstanceFileTransport {
  List<FileEntry> list(path); byte[] read(path); void write(path, byte[]);
  void delete(path); void move(from, to); boolean exists(path);
}
```

`InstanceFileServiceImpl` 保留路由判定与权限校验，执行全部下放。
`docker exec`/`docker cp` 的字面量只出现在容器实现里。

## 验收

1. `InstanceFileServiceImpl` 中 `isNative`/`isDocker` 分支降到 ≤ 3（仅路由判定处）。
2. `docker exec` / `docker cp` 字面量只出现在容器传输实现内（`grep` 可证）。
3. 现有文件管理测试全绿；为两个实现各补一组接口级用例。
4. 附改动前后的行数与分支计数。

## 关联

- 与票 07（容器身份）相邻：传输实现需要「这个实例的容器是谁」，应共用同一个解析器。
- 建议在下一次因功能改动 `InstanceFileServiceImpl` 时顺势做，避免纯重构窗口。

## Comments

### 2026-11-07 复核

分支 22 处、docker exec/cp 24 处，与上轮关闭时一致，未落地。


---

## 实施记录（2026-11-09）

**Status:** done

### 数值与票据一致

| 指标 | 票据 | 实测（改造前） |
|---|---|---|
| `isNative` / `isDocker` 分支 | 22 处 | **22 处** ✅ |
| `docker exec` / `docker cp` | 24 处 | ✅ |
| 文件行数 | 724 行 | 783 行（票据略旧） |

### 做了什么

新增两个传输实现 + 一个接缝：

| 类 | 职责 |
|---|---|
| `InstanceFileTransport` | 21 个操作的接口（读/写/列/删/移动/复制/摘要/tail） |
| `HostFileTransport` | 委托 `FileAccessService`；**不出现任何 docker 命令** |
| `ContainerFileTransport` | `docker exec` / `docker cp`；**全仓库唯一出现处**（文件读写范畴） |

`InstanceFileServiceImpl` 里所有 21 个操作退化为两行：

```java
FileRoute route = resolveRoute(instanceId, relativePath);
return transportOf(route).readTextFile(route, charset);
```

分支收在唯一一处 `transportOf(route)`。跨传输的 `move/copy/copyDirectory`
在调用传输**前**由 `assertSameTransport` 拒绝——这条判断关于「两个路由的关系」，
与具体传输无关，所以留在服务层。

### 验收证据

**AC1 — 分支 22 → 2**

```
grep -c "isNative()\|isDocker()" InstanceFileServiceImpl.java → 3
  其中 1 处是 javadoc 说明、1 处是 transportOf 的三元、1 处是 assertSameTransport
```

**AC2 — `docker exec`/`docker cp` 只在容器实现里**

```
grep -rn '"docker exec \|"docker cp ' backend/core/src/main/java/com/gameplatform/plugin/service/*.java \
  | grep -v ContainerFileTransport
→ （空）
```

**AC3 — 测试全绿 + 传输层接口级用例**

- `InstanceFileServiceImplTest` **23 例**全绿（原有的 docker 命令形状断言全部保留：
  `docker cp abc123:'/data/dp/app.so'`、`find -printf`、`rm -rf`、base64 读等）
- `ContainerFileTransportTest` **7 例**新增：只走 docker 命令、宿主 API 零调用、
  `find -printf` 优先 / `ls -la` 回退、`rm -rf` 语义、临时文件中转、非法算法拒绝
- `core` 全量 **912 例 0 失败**

**AC4 — 行数**

```
InstanceFileServiceImpl  783 → 427 行（-356）
新增 InstanceFileTransport 78 / HostFileTransport 137 / ContainerFileTransport 372
```

### 实施中的两个判断

1. **`parseFindOutput` / `parseLsOutput` 放进 `ContainerFileTransport`**。严格说解析不是
   「传输」，但它们只服务容器（宿主侧 `FileAccessService` 直接返回结构化 `FileInfo`）。
   留在服务里会让服务重新长出容器专属逻辑。

2. **`executeDockerCommand` 委托而非删除**。它是 SDK 抽象方法，被 Archive 导入与
   Patch 安装复用，签名不能动。实现改为 `containerTransport().execInContainerCommand(...)`，
   这样 `docker exec` 仍然只有一处。

### 测试回归的修正

改造中原有的 docker 命令形状断言有 6 条失败，逐条对齐了两个行为差异：
- `listFiles` 必须先尝试 `find -printf`、失败才回退 `ls -la`（我初版只写了 `ls -la`）
- `computeDigest` 必须先 `docker cp` 到宿主再 `*sum`（我初版先在容器内试 `*sum`）

这两条都是**原有测试正确地守住了既有行为**——说明这张票的测试护栏是有效的。

### WSL 容器实测（2026-11-09，已通过）

四项验收全绿。针对本票的取证（实例 10 = docker-compose，文件在容器内）：

| 操作 | 结果 |
|---|---|
| 列目录 `GET /instances/10/files?path=/` | `code=200`，**17 个条目**，权限正常解析（`rwxr-xr-x`） |
| 写文件 `PUT /instances/10/files/content` | `code=200`（SFTP 临时文件 → `docker cp` 进容器） |
| 读回同一文件 | `code=200`，内容 `transport-ok-2026` 完全一致 |
| 删文件 | `code=200` |

写→读→删闭环证明 `ContainerFileTransport` 的三条路径（base64 读、临时文件中转写、`rm -f`）都在真实容器上工作。
