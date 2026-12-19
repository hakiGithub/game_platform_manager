package com.gameplatform.plugin.store;

/**
 * 已下载字节的确定结论：文件不符合 GamePlatform 平台插件包静态规范。
 * 与下载/磁盘等“无法得出结论”的基础设施错误区分。
 */
public class PluginPackageRejectedException extends PluginStoreException {

    private final String reasonCode;

    public PluginPackageRejectedException(String reasonCode, String message) {
        super(message);
        this.reasonCode = reasonCode;
    }

    public String getReasonCode() {
        return reasonCode;
    }
}
