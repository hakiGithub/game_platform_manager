package com.gameplatform.plugin.store.config;

import com.gameplatform.plugin.config.PluginConfig;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 插件商店文件布局：活动 JAR 只在 pluginsDir 根目录，暂存/备份/事务日志在 .store 私有目录。
 */
@Component
@RequiredArgsConstructor
public class PluginStorePaths {

    private final PluginConfig pluginConfig;

    public Path pluginsDir() {
        return Path.of(pluginConfig.getPluginsDir()).toAbsolutePath().normalize();
    }

    public Path storeRoot() {
        return pluginsDir().resolve(".store");
    }

    public Path stagingRoot() {
        return storeRoot().resolve("staging");
    }

    public Path backupRoot() {
        return storeRoot().resolve("backup");
    }

    public Path journalRoot() {
        return storeRoot().resolve("journal");
    }

    public void ensureDirectories() {
        try {
            Files.createDirectories(pluginsDir());
            Files.createDirectories(stagingRoot());
            Files.createDirectories(backupRoot());
            Files.createDirectories(journalRoot());
        } catch (IOException e) {
            throw new IllegalStateException("无法创建插件商店目录: " + e.getMessage(), e);
        }
    }
}
