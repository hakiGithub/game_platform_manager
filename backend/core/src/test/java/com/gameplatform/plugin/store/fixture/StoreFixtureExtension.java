package com.gameplatform.plugin.store.fixture;

import com.gameplatform.plugin.extension.GameEnhancementExtension;
import org.pf4j.Extension;

/** 测试用 GameEnhancementExtension 标准实现。 */
@Extension
public class StoreFixtureExtension implements GameEnhancementExtension {
    @Override
    public String getGameCode() {
        return "fixture";
    }

    @Override
    public String getGameName() {
        return "Fixture Game";
    }

    @Override
    public String getVersion() {
        return "1.2.3";
    }

    @Override
    public String getDescription() {
        return "Store fixture extension";
    }
}
