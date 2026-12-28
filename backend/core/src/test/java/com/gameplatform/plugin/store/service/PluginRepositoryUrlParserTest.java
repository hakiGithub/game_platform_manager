package com.gameplatform.plugin.store.service;

import com.gameplatform.plugin.store.PluginStoreException;
import com.gameplatform.plugin.store.model.PluginStoreModels.PluginRepositoryUrl;
import com.gameplatform.plugin.store.model.PluginStoreModels.Provider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class PluginRepositoryUrlParserTest {

    @Test
    void acceptsGithubAndNormalizesGitSuffixAndSlash() {
        PluginRepositoryUrl url = PluginRepositoryUrlParser.parse("https://github.com/acme/game-plugin.git/");
        assertEquals(Provider.GITHUB, url.provider());
        assertEquals("acme", url.owner());
        assertEquals("game-plugin", url.repo());
        assertEquals("https://github.com/acme/game-plugin", url.canonicalUrl());
    }

    @Test
    void acceptsGitee() {
        PluginRepositoryUrl url = PluginRepositoryUrlParser.parse("https://gitee.com/acme/game-plugin");
        assertEquals(Provider.GITEE, url.provider());
        assertEquals("acme/game-plugin", url.slug());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "acme/game-plugin",
            "http://github.com/acme/game-plugin",
            "https://github.com/acme/game-plugin/releases",
            "https://github.com/acme/game-plugin?token=x",
            "https://github.com/acme",
            "https://github.com/acme/game-plugin#readme",
            "https://user:pass@github.com/acme/game-plugin",
            "https://github.com:443/acme/game-plugin",
            "https://gitlab.com/acme/game-plugin",
            "https://github.com/acme/.."
    })
    void rejectsShorthandNonHttpsExtraPathsAndOtherHosts(String raw) {
        assertThrows(PluginStoreException.class, () -> PluginRepositoryUrlParser.parse(raw));
    }
}
