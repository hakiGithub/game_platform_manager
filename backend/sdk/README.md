# GamePlatform Plugin SDK

面向第三方/独立仓库插件的公开 Maven SDK，Central 发布坐标：

```xml
<dependency>
    <groupId>io.github.hakigithub</groupId>
    <artifactId>gpm-plugin</artifactId>
    <version>1.0.0</version>
    <scope>provided</scope>
</dependency>
```

`gpm-plugin` 已传递包含 `gpm-api`，通常只需声明上面这一个依赖。所有 SDK 依赖都应在插件 POM 中标记为 `provided`（宿主运行时提供），不要打进插件 JAR。

## 模块

| 模块 | 路径 | 发布的 artifact |
|---|---|---|
| SDK 父 POM / 发布聚合 | `backend/sdk/pom.xml` | `io.github.hakigithub:gpm-sdk-parent:1.0.0` |
| 共享契约 | `backend/api` | `io.github.hakigithub:gpm-api:1.0.0` |
| 扩展点与宿主 SPI | `backend/plugin` | `io.github.hakigithub:gpm-plugin:1.0.0` |
| 版本对齐 BOM | `backend/sdk-bom` | `io.github.hakigithub:gpm-sdk-bom:1.0.0` |

使用 BOM（多模块插件项目推荐）：

```xml
<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>io.github.hakigithub</groupId>
            <artifactId>gpm-sdk-bom</artifactId>
            <version>1.0.0</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>
```

## 依赖边界

- `gpm-api` 只携带 DTO/VO 与校验、Swagger 注解；已移除未使用的 Jackson 运行依赖。
- `gpm-plugin` 将 PF4J、Spring Web、Lombok 标为 `provided`，避免插件错误打包宿主框架。
- SDK 使用独立父 POM，不再继承主应用 `gpm-parent` 的 Spring Boot/全量依赖管理。
- SDK 强制 UTF-8、Java 17、保留参数名（`-parameters`），发布 `-sources.jar` 与 `-javadoc.jar`。

## 主平台内构建

```bash
# 仅构建与测试 SDK 发布物
mvn -B -f backend/sdk/pom.xml clean verify

# 安装到本地仓库（平台 core 与本地插件开发使用）
mvn -B -f backend/sdk/pom.xml clean install

# 主平台全量（core -am 会自动带上 SDK 模块）
mvn -B -f backend/pom.xml -pl core -am test
```

## 发布到 Maven Central

### GitHub Actions（推荐）

工作流：`.github/workflows/sdk-central.yml`（workflow 名称 `sdk-central`），发布集合为 `gpm-sdk-parent` + `gpm-api` + `gpm-plugin` + `gpm-sdk-bom`。

- **触发方式**：
  - 推送与 SDK 版本一致的 tag，例如 `v1.0.0` ↔ `backend/sdk/pom.xml` 的 `1.0.0`（tag 版本不一致会拒绝执行）；
  - Actions 页面手动 `Run workflow`（`sdk-central`），可勾选/取消 `auto_publish`（`false` 时上传到 Central Portal 后需人工点 Publish）。
- **重复发布保护**：发布前探测 Maven Central 上的 `gpm-plugin` 版本，若已存在则直接失败，不会覆盖旧版本。
- **GitHub Secrets**（与 `cloud_list_platform` 同名）：
  - `MAVEN_CENTRAL_USERNAME`、`MAVEN_CENTRAL_PASSWORD`：Central Portal User Token（不是登录密码）；
  - `GPG_PRIVATE_KEY`：`gpg --armor --export-secret-keys <KEYID>` 导出的 ASCII 私钥；
  - `GPG_PASSPHRASE`：可选，私钥口令；当前发布私钥（指纹 `E8C7AEBC7E0409F6CA668FB636E2EE282A040783`）无口令，无需配置。

> 注意：推送 `v*` tag 同时也会触发 `docker-build.yml`。若只想先发 SDK，可先用 Actions 手动触发 `sdk-central`；SDK 上架 Central 后外部插件仓库才能脱离本地 `mvn install` 直接解析。

### 本地手动发布

发布配置位于 `backend/sdk/pom.xml` 的 `release` profile，使用 Sonatype Central Portal 的 `central-publishing-maven-plugin`（自动发布、等待 `published`）与 `maven-gpg-plugin`。

前置条件（首次或换机时配置一次）：

1. 在 [Central Portal](https://central.sonatype.com) 验证命名空间 `io.github.hakigithub`（GitHub 账号 `hakiGithub` 归属）并创建 User Token。
2. 将 [settings-central.example.xml](settings-central.example.xml) 复制为 `%USERPROFILE%\.m2\settings.xml`（Git Bash：`~/.m2/settings.xml`），填写 server id `central`（username 为 token key，password 为 token secret）。Maven 默认只读取该路径；可用 `mvn -X validate` 的 `Reading user settings from ...` 确认生效路径。
3. 准备 GPG 私钥（推荐将公钥发布到 `keys.openpgp.org`）；口令通过环境变量 `MAVEN_GPG_PASSPHRASE` 提供，或使用 gpg-agent。
4. 确认版本为正式版（不能是 `SNAPSHOT`）。

Git Bash（`gpg` 已在 PATH）：

```bash
# 完整发布（签名、上传、自动发布、等待 Central 校验通过）
MAVEN_GPG_PASSPHRASE='***' mvn -B -f backend/sdk/pom.xml -Prelease clean deploy

# 仅本地验证签名/源码/文档产物，不上传
MAVEN_GPG_PASSPHRASE='***' mvn -B -f backend/sdk/pom.xml -Prelease clean verify
```

Windows PowerShell（确保持有 `E8C7AEBC…` 私钥的 GnuPG/Gpg4win `bin` 目录在 PATH 中；不要改用 Git 自带 `gpg.exe`，它的默认 keyring 路径不同，会报 `No secret key`）：

```powershell
# 私钥无口令时无需设置 MAVEN_GPG_PASSPHRASE；有口令时再设置：
# $env:MAVEN_GPG_PASSPHRASE = '***'
mvn -B -f backend/sdk/pom.xml -Prelease clean deploy
```

可选指定签名密钥：`-Dgpg.keyname=<KEY_ID>`。切勿把 token、私钥或口令写入仓库。

发布后可在 [Maven Central Search](https://search.maven.org/search?q=g:io.github.hakigithub) 或 `https://repo1.maven.org/maven2/io/github/hakigithub/gpm-plugin/1.0.0/` 检查。
