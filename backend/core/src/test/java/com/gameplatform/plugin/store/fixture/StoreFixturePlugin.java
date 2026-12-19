package com.gameplatform.plugin.store.fixture;

import org.pf4j.Plugin;
import org.pf4j.PluginWrapper;

/** 测试用平台插件入口：真实继承 PF4J Plugin 并带规范构造器。 */
public class StoreFixturePlugin extends Plugin {
    public StoreFixturePlugin(PluginWrapper wrapper) {
        super(wrapper);
    }
}
