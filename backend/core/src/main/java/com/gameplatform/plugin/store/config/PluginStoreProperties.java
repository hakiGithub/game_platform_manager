package com.gameplatform.plugin.store.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 平台插件商店配置（ADR-0038）。
 */
@Data
@Component
@ConfigurationProperties(prefix = "game-platform.plugin-store")
public class PluginStoreProperties {

    /** 单个 JAR 资产最大字节数，默认 512 MiB。 */
    private long maxArtifactSize = 512L * 1024 * 1024;

    /** 每个源一次最多收录的已发布 Release 数。 */
    private int maxReleasesPerSource = 100;

    /** 每轮目录校验最多检查的 JAR 候选数。 */
    private int maxInspectionCandidates = 100;

    /** 单个目录校验任务同时检查和下载的候选数。 */
    private int inspectionConcurrency = 2;

    /** Release 元数据 API 单次请求超时。 */
    private long apiTimeoutSeconds = 20;

    /** 单个资产下载总超时。 */
    private long downloadTimeoutSeconds = 600;

    /** 临时网络错误的最大总尝试次数。 */
    private int retryAttempts = 3;
}
