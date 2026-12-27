# 共享契约：四款游戏插件的冻结接口约定

> 定稿：2026-12-25 ｜ 状态：**冻结**，实现期间不得单方面修改
> 目的：多个智能体并行实现时，只靠这份契约对齐，不靠互相看代码。

---

## 0. 环境事实（已验证）

| 项 | 值 |
|---|---|
| Java / Maven | 17.0.16 / Maven 3.9.11 |
| 本地 Maven 仓库 | `D:\dev\maven_repo`（由 `~/.m2/settings.xml` 指定） |
| SDK 已安装 | gpm-api 1.0.0 / gpm-plugin 1.0.0 / gpm-sdk-bom 1.0.0 / gpm-parent 1.0.0-SNAPSHOT |
| 基线验证 | `mvn -o -f plugin-7dtd/pom.xml -DskipTests compile` 返回 0 |
| 构建命令 | `mvn -B -o -f {pluginDir}/pom.xml -DskipTests compile` |

插件仓库均在 `D:\program\ai\gpm-workspace\plugin-{name}\`，每个都是独立 git 仓库，不在主仓库内。

---

## 1. 命名契约（最高优先级）

| 游戏 | 仓库目录 | plugin.id | gameCode | Java 包名 | 前端前缀 |
|---|---|---|---|---|---|
| 我的世界 | plugin-minecraft | plugin-minecraft | minecraft | com.gameplatform.plugin.minecraft | Mc |
| FreeKill/新月杀 | plugin-freekill | plugin-freekill | freekill | com.gameplatform.plugin.freekill | Fk |
| FiveM | plugin-fivem | plugin-fivem | fivem | com.gameplatform.plugin.fivem | Fv |
| 龙之谷 | plugin-dn | plugin-dn | dn | com.gameplatform.plugin.dn | Dn |

---

## 2. 菜单与路由契约（不一致 = 菜单点击白屏）

规则：getMenus() 的 path 必须与 frontend/src/router/index.ts 的 path 逐字相同。

### 2.1 我的世界（minecraft）

| order | path | title | icon | requireInstance |
|---:|---|---|---|---|
| 1 | /dashboard | 概览 | Odometer | true |
| 10 | /console | 控制台 | Monitor | true |
| 20 | /players | 玩家管理 | User | true |
| 30 | /worlds | 世界管理 | MapLocation | true |
| 40 | /plugins | 插件与模组 | Box | true |
| 50 | /settings | 服务器配置 | Setting | true |
| 60 | /logs | 日志 | Document | true |
| 70 | /backups | 备份 | FolderOpened | true |
| 80 | /schedules | 定时任务 | Timer | true |

### 2.2 FreeKill（freekill）

| order | path | title | icon | requireInstance |
|---:|---|---|---|---|
| 1 | /dashboard | 概览 | Odometer | true |
| 10 | /console | 控制台 | Monitor | true |
| 20 | /players | 玩家管理 | User | true |
| 30 | /rooms | 房间 | Grid | true |
| 40 | /packages | 拓展包 | Box | true |
| 50 | /settings | 服务器配置 | Setting | true |
| 60 | /logs | 日志 | Document | true |

### 2.3 FiveM（fivem）

| order | path | title | icon | requireInstance |
|---:|---|---|---|---|
| 1 | /dashboard | 概览 | Odometer | true |
| 10 | /console | 控制台 | Monitor | true |
| 20 | /players | 玩家管理 | User | true |
| 30 | /resources | 资源管理 | Box | true |
| 40 | /settings | 服务器配置 | Setting | true |
| 50 | /logs | 日志 | Document | true |

### 2.4 龙之谷（dn）

| order | path | title | icon | requireInstance |
|---:|---|---|---|---|
| 1 | /dashboard | 概览 | Odometer | true |
| 10 | /accounts | 账号管理 | User | true |
| 20 | /characters | 角色管理 | Avatar | true |
| 30 | /mail | 邮件发放 | Message | true |
| 40 | /cash | 点券管理 | Coin | true |
| 50 | /restraints | 封禁管理 | Lock | true |
| 60 | /logs | 日志查询 | Document | true |

---

## 3. API 路径契约

前缀固定 /api/plugin/{gameCode}/ ，跨插件重复注册会抛 PluginPathConflictException。

| 插件 | 示例 |
|---|---|
| minecraft | /api/plugin/minecraft/rcon/execute 、/players/list 、/plugins/install |
| freekill | /api/plugin/freekill/console/exec 、/players/list 、/packages/install |
| fivem | /api/plugin/fivem/bridge/exec 、/players/list 、/resources/toggle |
| dn | /api/plugin/dn/db/test 、/accounts/list 、/mail/send |

统一响应：宿主 Result<T>，code=200 表示成功。

---

## 4. 持久化契约

- 每个插件只用自己的 ExtensionModel 类，禁止跨插件 import
- 物理表名由框架生成 ext_{pluginId}_{kind}，插件无需建表
- name 字段作业务标识，建议 {instanceId}-{业务ID}
- 敏感字段明文存储但 API 不回传（与 dnf-tw DbProfileSpec 先例一致）

| 插件 | 资源类 | 用途 |
|---|---|---|
| minecraft | McConnectionConfig | RCON 连接信息 |
| minecraft | McPlayerProfile | 玩家档案缓存 |
| freekill | FkPlayerProfile | 玩家档案 |
| fivem | FvBridgeConfig | bridge 共享密钥 |
| dn | DnDbProfile | 复刻 dnf-tw DbProfileSpec |

---

## 5. 通信层契约（各插件独立实现，接口形状统一）

目录 com.gameplatform.plugin.{game}.service，接口形状：

```java
interface {Game}ConnectionService {
    boolean testConnection(long instanceId);
    String  execute(long instanceId, String command);
}
```

### 5.1 各插件通信路线（调研已定）

| 插件 | 主通道 | 端口 | 备注 |
|---|---|---|---|
| minecraft | RCON + Query(可选) | RCON 25575 | 必须自行处理哨兵语义，见 §6 |
| freekill | UDP fkGetDetail + 控制台 | 9527 TCP+UDP | 剥 ANSI；玩家名白名单校验防注入 |
| fivem | /dynamic.json 只读 + 自建 bridge resource | 30120 | bridge 未就绪时降级为只读 |
| dn | MSSQL 存储过程 | db:1433 或 33579 | 禁止直接 INSERT/UPDATE 业务表 |

### 5.2 龙之谷 DB 连接字段（复刻 dnf-tw，仅改默认值）

| 字段 | 默认值 | 说明 |
|---|---|---|
| dbHost | db | compose 服务名 |
| dbPort | 1433 | 容器内网；宿主侧是 33579 |
| dbUser | DragonNest | - |
| dbPassword | 空，必填 | 敏感不回传 |
| tunnelMode | tunnel | direct 可选 |
| dbDriver | mssql | 用 mssql-jdbc |

---

## 6. 我的世界 RCON 方言（关键跨插件依赖）

宿主 RconProtocol.sendCommand() 只读一个包，而 MC 长输出按 4096 UTF-16 字符分片，会被截断。

决策：在我的世界插件内实现 MinecraftRconClient，不改宿主 core（平台层零改动原则）。

算法照抄 itzg rcon-cli 的 Execute()（源码 rcon/rcon.go:115-173 已核对）：

1. 写命令包 id=A，单次 write
2. 循环读包，跳过 id != A 的残留包，读到第一个 id == A 追加 body 后 break
3. 此时才写哨兵包 id=B, type=0, 空 body
4. 循环读包：id == B 结束；id == A 继续追加
5. 哨兵阶段每包重置读超时；超时则永久降级 noTerminator=true，返回已收到内容

注意：宿主 readPacket() 有 length > 4096 校验；自行实现时不设此限制。

---

## 7. 前端契约（Wujie 子应用）

| 项 | 约定 |
|---|---|
| 入口 | frontend/src/main.ts -> createApp + router |
| 路由 | createWebHashHistory，hash 路由 |
| 基址 | vite.config.ts 中 base 为相对路径 |
| 产物 | dist/，构建后拷到 src/main/resources/ui/ |
| SDK | utils/runtime.ts 实现 detectMode()：wujie / dev |
| 宿主上下文 | utils/pluginSDK.ts 拿 instanceId / gameCode / token / apiBase |
| 弹层修正 | utils/wujiePopperFix.ts，不要用 popper-options 或 teleported |
| 样式 | 复制 styles/variables.scss，不得跨目录 import 宿主 CSS |
| 开发端口 | minecraft 3102 / freekill 3103 / fivem 3104 / dn 3105 |

参考实现：plugin-7dtd/frontend/（6 页最干净）与 plugin-l4d2/frontend/（18 页最全）。

---

## 8. 部署契约

所有插件只声明 docker-compose（用户既定决策）：

```java
@Override
public List<DeployConfigDeclaration> getDeployConfigs() {
    return List.of(new DeployConfigDeclaration("docker-compose", {Game}DeployConfig.build()));
}
```

| 插件 | 镜像 | 关键要求 |
|---|---|---|
| minecraft | itzg/minecraft-server | EULA=TRUE、TYPE、VERSION、MEMORY |
| freekill | 自建或 firfe/freekill | 必须 tty 与 stdin_open；9527 的 TCP 和 UDP 都要映射 |
| fivem | spritsail/fivem | 必须 tty true，否则启动即崩；需要 LICENSE_KEY |
| dn | 自建 dn50-wine + mssql 2019 | 见龙之谷方案文档第 8 节三项取舍 |

---

## 9. 写作用域划分（并行安全的唯一保证）

| 智能体 | 可写路径（严格不越界） |
|---|---|
| 我的世界-后端 | plugin-minecraft/plugin-minecraft-core/src/main/** 、plugin-minecraft/pom.xml 、plugin-minecraft/plugin-minecraft-core/pom.xml |
| 我的世界-前端 | plugin-minecraft/frontend/** 、plugin-minecraft/plugin-minecraft-core/src/main/resources/ui/** |
| FreeKill | plugin-freekill/** 全部 |
| FiveM | plugin-fivem/** 全部 |
| 龙之谷 | plugin-dn/** 全部 |
| 平台技术债 | game_platform_manger/backend/core/src/main/resources/games/minecraft.yml 与 mcb.yml |

跨作用域改动一律禁止：发现契约需要变更，停下来报告，由 lead 更新本文件后统一通知。

---

## 10. 完成定义（DoD）

每个插件交付时必须满足：

- mvn -B -o -f plugin-{x}/pom.xml -DskipTests compile 返回 0
- mvn -B -o -f plugin-{x}/pom.xml test 零失败，至少 1 个 UT 覆盖核心解析逻辑
- plugin.properties 六项齐全：plugin.id / plugin.class / plugin.version / plugin.gameCode / plugin.basePackage / plugin.provider
- getMenus() 的 path 与 frontend/src/router/index.ts 逐字一致（以本文件第 2 节为准）
- getDeployConfigs() 返回 docker-compose 声明
- Controller 路径前缀 /api/plugin/{gameCode}/
- README.md 说明通信路线与已知限制
- 前端 npm run build 成功（若交付前端）