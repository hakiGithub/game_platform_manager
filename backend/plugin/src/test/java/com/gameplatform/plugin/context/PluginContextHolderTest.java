package com.gameplatform.plugin.context;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PluginContextHolderTest {

    @AfterEach
    void clearRegistry() {
        PluginContextHolder.clearAll();
    }

    @Test
    void registersAndResolvesContextByPluginIdAndGameCode() {
        PluginContextHolder.register(context("plugin-l4d2", "l4d2"));

        assertTrue(PluginContextHolder.isRegistered("plugin-l4d2"));
        assertEquals("l4d2", PluginContextHolder.getContext("plugin-l4d2").orElseThrow().getGameCode());
        assertEquals("plugin-l4d2", PluginContextHolder.getByGameCode("l4d2").orElseThrow().getPluginId());
        assertEquals(1, PluginContextHolder.getAllContexts().size());
    }

    @Test
    void ignoresInvalidRegistrationsAndNullLookups() {
        PluginContextHolder.register(context(" ", "l4d2"));
        PluginContextHolder.register(context(null, "l4d2"));
        PluginContextHolder.register(null);

        assertFalse(PluginContextHolder.isRegistered(" "));
        assertTrue(PluginContextHolder.getContext(null).isEmpty());
        assertTrue(PluginContextHolder.getByGameCode(null).isEmpty());
        assertEquals(Optional.empty(), PluginContextHolder.getByGameCode("missing"));
    }

    @Test
    void unregistersContext() {
        PluginContextHolder.register(context("plugin-l4d2", "l4d2"));

        PluginContextHolder.unregister("plugin-l4d2");
        PluginContextHolder.unregister(null);

        assertTrue(PluginContextHolder.getContext("plugin-l4d2").isEmpty());
        assertTrue(PluginContextHolder.getAllContexts().isEmpty());
    }

    private static PluginContext context(String pluginId, String gameCode) {
        return new PluginContext() {
            @Override
            public String getPluginId() {
                return pluginId;
            }

            @Override
            public String getGameCode() {
                return gameCode;
            }

            @Override
            public String getGameName() {
                return "Left 4 Dead 2";
            }

            @Override
            public String getVersion() {
                return "1.0.0";
            }

            @Override
            public Map<String, String> getCustomProperties() {
                return Map.of();
            }
        };
    }
}
