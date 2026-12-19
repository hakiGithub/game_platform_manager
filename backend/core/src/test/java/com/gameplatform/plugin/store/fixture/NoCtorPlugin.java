package com.gameplatform.plugin.store.fixture;

import org.pf4j.Plugin;

/** 是 Plugin 子类，但没有 PF4J 所需的 (PluginWrapper) 构造器。 */
public class NoCtorPlugin extends Plugin {
    public NoCtorPlugin() {
        super(null);
    }
}
