# 02 — Steam302 代理是部署的前置条件，但脚本与文档从未提及

**Status:** ready-for-agent
**Type:** bug
**来源:** 架构评审 2026-11-07 票 01/07 的 WSL 实测（2026-11-08）

## 现象

`scripts/deploy-image.sh` 在国内网络环境下构建前端镜像必然失败：

```
docker build -f Dockerfile.frontend ...
Step 1/10 : FROM node:20-alpine
Get "https://registry-1.docker.io/v2/": dial tcp 127.0.0.1:443: connect: connection refused
```

第一次实测时我把这当成「机器环境问题」，用 `docker.m.daocloud.io` 镜像站绕行——
**这是误判**。本机本就有 Steam302（ADR-0019）提供 Docker Hub 加速，
用户指出启动它即可：

```sh
docker run -d --name steam302 --restart unless-stopped --network host \
  -v /opt/steam302:/data \
  registry.cn-shenzhen.aliyuncs.com/haki_hub/gfw-302:15.0.4
```

启动后实测：`docker pull hello-world` 与 `maven` / `eclipse-temurin` / `node` / `nginx`
四个基础镜像全部直连拉取成功，前端镜像走标准 `Dockerfile.frontend` 构建通过。

## 但脚本和文档都没有这条前置条件

- `scripts/deploy-image.sh` 的预检（第 0 步）只检查 `curl` 和插件 jar 是否存在，
  不探测 Docker Hub 可达性。
- `docker/README.md` 与部署文档里没有提到 Steam302。
- `docs/plugins.md` / ADR-0019 记录了 Steam302 能力本身，但没有把它和「构建镜像」关联起来。

后果：新人（或 CI）在第一次 `deploy-image.sh` 时会撞上 `connection refused`，
且错误信息完全指向网络/daemon，不指向「你需要先起代理」。我自己就在这里误判了一次，
绕了弯路。

## 值得注意：Steam302 与平台的循环依赖

Steam302 本身是平台的一个功能（实例页可安装配置），但**构建平台镜像**又依赖它已在运行。
这个循环必须在文档里讲清楚：全新环境的正确顺序是
「先手工 `docker run` 一个 gfw-302 → 再 `deploy-image.sh`」。

## 候选修复方向

1. 脚本预检增加 Docker Hub 可达性探测（`docker pull` 一个极小镜像，或
   `curl --cacert /opt/steam302/steamcommunityCA.pem https://registry-1.docker.io/v2/`）。
   不可达时输出：`检测到 Docker Hub 不可达。国内环境请先启动 Steam302 代理：<可直接复制的 docker run 命令>`。
2. 检测到 `/opt/steam302` 存在但容器未运行时，提示「检测到 Steam302 已安装但未运行，是否启动」。
3. 部署文档补一节「镜像构建前置：Docker Hub 可达性 / Steam302」。

## 验收

1. Docker Hub 不可达时，脚本在构建**之前**给出明确的中文提示与可复制的修复命令，
   而不是让 Docker 打印 `dial tcp 127.0.0.1:443: connect: connection refused`。
2. Docker Hub 可达时，预检不产生任何额外噪音。
3. 文档中存在「构建镜像需要 Docker Hub（国内需 Steam302）」的说明。

## 关联

- 与票 01（backend 私有依赖）同属 `deploy-image.sh` 的环境前置缺失，可同一轮修。
- ADR-0019 定义了 Steam302 能力；本票只要求把它接进部署前置检查，不改 Steam302 本身。
