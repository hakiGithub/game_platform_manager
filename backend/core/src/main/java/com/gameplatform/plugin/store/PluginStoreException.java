package com.gameplatform.plugin.store;

/**
 * 插件商店可读业务失败；消息直接面向用户且不得包含令牌。
 */
public class PluginStoreException extends RuntimeException {
    public PluginStoreException(String message) {
        super(message);
    }

    public PluginStoreException(String message, Throwable cause) {
        super(message, cause);
    }
}
