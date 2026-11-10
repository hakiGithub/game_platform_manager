# 08 — 插件拿到的是裸 Map，容器/数据根身份规则跨层再推导五遍（新）

**Status:** done-1of2
**Type:** task
**来源:** 架构评审 2026-11-07（候选 8，强度 Strong）

## 现象

插件面向的查询接口把「实例的运行时事实」作为无类型 Map 交出：

- `InstanceQueryService.java:26,34,42,50,58` — 5 个方法返回 `InstanceVO`，
  而它的 `getConfigInfo()` / `getRuntimeMetadata()` 都是 `Map<String,Object>`
- `GameEnhancementExtension.java:124,137` — 直接接裸 `Map`

于是「这个实例的容器是谁 / 数据根在哪」这条规则在插件侧被**再推导五遍**：

| 位置 | 取法 |
|---|---|
| `../plugin-dnf-tw` `InstanceDbResolver.java:50` | `MYSQL_PORT`，默认 `3000` |
| `../plugin-dnf-tw` `InstanceDbResolver.java:53` | `DNF_DB_ROOT_PASSWORD`，默认 `88888888` |
| `RestartService.java:318` | `runtimeMetadata.get("containerId")` |
| `RestartService.java:332` | 三个拼法依次猜测 |
| 各插件 handler | 各自解析 `TaskPayload` |

DNF 那两处硬编码默认值是**生产凭据字面量**，且当实例配置缺键时会静默连接到
`127.0.0.1:3000` 的 root/88888888。

## 根因

主应用知道「实例 42 的容器是 X、数据根是 Y」，却把这件事实以字符串键的形式
交给插件重新发现。ADR-0002 的隔离规约是对的（插件自管业务配置），但它没有规定
**宿主必须交出已推导好的运行时事实**，于是每个插件自己推导一遍。

## 修复建议

一个 `InstanceRuntime` module（宿主侧实现，SDK 侧暴露为接口）：

```java
interface InstanceRuntime {
  String containerId();      // 已解析，可能 absent
  String containerName();
  Path   dataRoot();         // 已解析的宿主侧数据根
  String deployType();
  int    declaredPort(String key);   // 唯一端口查询入口
  Map<String,String> requiredSecret(String key);
}
```

`InstanceQueryService` 增加返回 `InstanceRuntime` 的方法；插件不再读
`runtimeMetadata` 的字符串键。DNF 的两处硬编码改为**报缺失**，而不是猜默认值。

与票 07 的关系：`InstanceRuntime.containerId()` 的实现就是票 07 的解析器，
不是第二份。

## 验收

1. 插件源码中 `runtimeMetadata.get(` / `configInfo.get(` 的命中数降到 **0**
   （或仅剩明确标注为 legacy 的兼容读取）。
2. `../plugin-dnf-tw` 的 `3000` / `88888888` 硬编码删除，改为缺失即失败并给出清晰错误。
3. `RestartService` 的三拼法兜底链删除（与票 07 共用）。
4. SDK 暴露的接口不含 `Map<String,Object>` 形参。
5. 附改动前后 grep 计数；三个 Java 插件都能编译通过。

## 关联

- 票 07 是它的实现底座（同一份容器身份解析）。
- ADR-0017（实例动态信息 Provider）相邻但不是同一件事：17 号是「玩家数」这类
  可降级的动态信息，本票是「容器/数据根」这类不可猜测的身份事实。
- 建议补一条 ADR：宿主与插件之间交什么，不交什么。

## Comments

### 2026-11-07 复核

插件面向 5 个接口方法返回含裸 Map 的 VO；身份规则在插件侧再推导五遍，
其中两处是硬编码凭据默认值。


---

## 实施记录（2026-11-09）

**Status:** done-1of2（已修掉硬编码凭据；`InstanceRuntime` 契约抽取未做，理由见末尾）

### 先修正票据里的事实

| 票据陈述 | 实测 |
|---|---|
| 规则「再推导五遍」 | 实测插件 main 源码里 map 键读取共 **5 处**：DST 1（`DstConstants.CONFIG_KEY`）、DNF 3（`database` / `MYSQL_PORT` / `DNF_DB_ROOT_PASSWORD`）、l4d2 1（`RestartService`，票 07 已改为走 `ContainerIdentity`） |
| `RestartService.java:318` 直读 containerId、`:332` 三拼法猜测 | ✅ 成立，但**票 07 已修**：现在两个都走 `ContainerIdentity.recordedContainerId` / `containerNameOf` |
| DNF 硬编码 `3000` / `88888888` 是生产凭据 | ✅ **成立，且这是本票最有价值的部分** |

也就是说票据列的 5 处里，2 处已随票 07 消失，真正剩下的是 DNF 的 3 处。

### 已做：删除硬编码密码（安全修复）

`InstanceDbResolver.java` 里：

```java
- private static final String DEFAULT_ROOT_PASSWORD = "88888888";
...
- String password = str(database.get("password"),
-         str(configInfo.get("DNF_DB_ROOT_PASSWORD"), DEFAULT_ROOT_PASSWORD));
+ String password = str(database.get("password"),
+         configInfo != null ? str(configInfo.get("DNF_DB_ROOT_PASSWORD"), null) : null);
+ if (password == null || password.isBlank()) {
+     throw new IllegalStateException("实例 " + instanceId + " 缺少数据库密码：..."
+             + "（插件不再使用内置默认密码）");
+ }
```

**为什么这是真实缺陷而不是代码风格**：配置缺键时，插件会静默连到
`127.0.0.1:3000` 的 `root/88888888`。连错库比连不上危险得多——运维看到「连接成功」
会以为配置没问题，然后在错误的库上执行 GM 操作。

保留的两个「默认值」也重新注释了性质，因为它们不是凭据：
- `DEFAULT_HOST = "127.0.0.1"` —— SSH 隧道的远端回环，是拓扑
- `DEFAULT_MYSQL_PORT = 3000` —— DNF 镜像内 MySQL 的固定监听端口，是拓扑常量

### 测试

`InstanceDbResolverTest` 新增 **6 例**（plugin-dnf-tw）：
`database` 段直用、裸 compose 变量仍受支持、**密码缺失抛错**、空白密码抛错、
`configInfo` 为 null 抛错、非 dnf_tw 实例被拒。

`plugin-dnf-tw` 全量 **40 例 0 失败**。

### 为什么没做 `InstanceRuntime` 契约抽取

票据的第 1/4 条验收要求「插件源码中 `runtimeMetadata.get(` / `configInfo.get(` 命中数降到 0」
且「SDK 暴露的接口不含 `Map<String,Object>`」。这需要：

1. 在 SDK（`backend/plugin`）新增 `InstanceRuntime` 接口
2. 在 core 实现它（`containerId` 直接复用票 07 的 `ContainerIdentity`）
3. `InstanceQueryService` 增加方法
4. **修改 3 个外部插件仓库**全部改用它（dst / dnf-tw / 7dtd 不在本仓库）
5. `GameEnhancementExtension` 的两个 `Map` 形参也要改——这是**已发布的插件扩展点契约**，
   改了要所有插件同步升级

这与票 09 第 2 步是同一类问题：不是「删掉调用方不会重新长出依赖」的干净删除，
而是跨 4 个仓库 + 破坏插件二进制兼容的契约迁移。按既有做法应独立成票逐仓库推进。

**且收益已经大幅下降**：票 07 把容器身份收进 `ContainerIdentity` 后，插件侧真正「重新推导
容器是谁」的只剩 l4d2 一处（已改为调用 module）；剩下 5 处 map 读取里，DST 那处读的是
自己的业务配置段（`DstConstants.CONFIG_KEY`），**本来就该由插件自管**（ADR-0002）。

因此如实标注 `done-1of2`：安全缺陷已消除，契约迁移待独立评估。

### WSL 容器实测（2026-11-09）

重新打包 `plugin-dnf-tw` 并热替换挂载目录，重启后端后：

- 4 个插件全部 `STARTED`，日志无 dnf-tw 相关 ERROR
- 实例 10（dnf_tw）的 `configInfo.database.password` 与 `DNF_DB_ROOT_PASSWORD` **均存在**，
  因此新代码不会误伤存量实例
- 真实 DB 查询打通：`/api/plugin/dnf_tw/instances/10/accounts` → `code=200, total=2`
  （返回真实账号记录）；`/api/plugin/dnf_tw/instances/10/auction/state` → `code=200`

即：**凭据解析路径完好**，只是不再接受「没有密码」的情况。

> 环境注记：主机记录 IP 在 WSL 重启后过期（`192.168.111.253` → 实际 `192.168.31.85`），
> 导致首次调用报 SSH 隧道超时。临时改 IP 完成验证后已还原。
> 这类反复出现的噪音值得单独开票：平台的 WSL 主机 IP 是动态的，每次重启都会失联。
