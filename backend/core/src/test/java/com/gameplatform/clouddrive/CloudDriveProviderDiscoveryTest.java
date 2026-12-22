package com.gameplatform.clouddrive;

import com.haki.clouddrive.sdk.CloudDriveClient;
import com.haki.clouddrive.sdk.CloudDriveConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 依赖升级回归：主应用 classpath 必须能经 ServiceLoader 发现全部显式依赖的 Provider，
 * 尤其是随 clp 更新新增的移动云盘 139（clp-provider-yun139）。
 */
class CloudDriveProviderDiscoveryTest {

    @Test
    void discoversAllBundledProvidersIncludingYun139(@TempDir Path dataDir) {
        try (CloudDriveClient client = CloudDriveClient.create(
                CloudDriveConfig.builder(dataDir).probeIntervalMillis(0).build())) {
            assertThat(client.providerTypes()).contains(
                    "baidu", "bdpan", "quark", "uc", "cloud189", "aliyun", "xunlei", "yun139", "openlist");
        }
    }
}
