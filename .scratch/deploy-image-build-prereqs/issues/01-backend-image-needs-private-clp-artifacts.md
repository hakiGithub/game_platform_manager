# 01 — `Dockerfile.backend` 在干净机器上必然构建失败（私有 clp-* 不在公共仓库）

**Status:** ready-for-agent
**Type:** bug
**来源:** 架构评审 2026-11-07 票 01/07 的 WSL 实测（2026-11-08）

## 现象

`scripts/deploy-image.sh` 在目标机上执行：

```
docker build -f Dockerfile.backend -t game-platform-backend:$VERSION ../backend
```

`Dockerfile.backend` 的构建阶段跑 `mvn -B -pl core -am package -DskipTests`，必然失败：

```
[ERROR] Failed to execute goal on project game-platform-core:
Could not resolve dependencies for project com.gameplatform:game-platform-core:jar:1.0.0-SNAPSHOT
[ERROR] dependency: com.haki.clouddrive:clp-sdk:jar:0.1.0 (compile)
	Could not find artifact com.haki.clouddrive:clp-sdk:jar:0.1.0 in central
[ERROR] dependency: com.haki.clouddrive:clp-provider-aliyun:jar:0.1.0
[ERROR] dependency: com.haki.clouddrive:clp-provider-cloud189:jar:0.1.0
[ERROR] dependency: com.haki.clouddrive:clp-provider-xunlei:jar:0.1.0
[ERROR] dependency: com.haki.clouddrive:clp-provider-openlist:jar:0.1.0
```

## 这不是网络问题

同一次构建中 `Game Platform Plugin` 模块编译成功、`mvn dependency:go-offline` 也走通了，
说明 Maven Central 可达。五个 `clp-*` 构件是同级仓库 `../cloud_list_platform` 的本地产物，
**从未发布到任何公共仓库**。

`backend/AGENTS.md`「常用命令」已把前置步骤写在最前面：

```bash
cd ../cloud_list_platform
mvn -pl clp-sdk -am install -DskipTests
```

但 `Dockerfile.backend` 与 `scripts/deploy-image.sh` 都没有体现这一点——
容器内的 Maven 看不到宿主机 `~/.m2`，所以「本地装过」不等于「镜像里能解析」。

## 影响

任何没有预先 `install` 过 `clp-*` 的机器（CI、新开发机、生产部署机）跑
`deploy-image.sh` 都会在 backend 阶段失败。当前唯一可用路径是手工改用
`docker/Dockerfile.backend.prebuilt` + 本地 `mvn package` 产物，脚本未提供。

## 候选修复方向

1. **给 Dockerfile 传入宿主 Maven 仓库**：`-v ~/.m2:/root/.m2:ro` 或
   `--build-arg MAVEN_REPO`，脚本在预检里明确要求先 install 兄弟仓库。
2. **把 prebuilt 路径做成一等公民**：`deploy-image.sh --prebuilt` 开关，
   自动化「本地 mvn package → 用 Dockerfile.backend.prebuilt 打镜像」。
3. **发布 clp-* 到私有仓库**（阿里云），镜像内配置 mirror。改动最大但最干净。

## 验收

1. 在一台**从未 install 过 clp-*** 的环境上，`scripts/deploy-image.sh --host wsl` 能跑到底
   （或给出明确的前置步骤错误，而不是 Maven 的一屏 stacktrace）。
2. 脚本预检阶段能检测 `clp-sdk` 是否可解析，缺失时输出可直接复制的修复命令。
3. `docs` 或 `README` 里「部署」一节补充该前置条件。

## 关联

- 与票 02（Steam302 前置）同属 `deploy-image.sh` 的环境前置缺失。
