package com.gameplatform.plugin.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gameplatform.plugin.context.PluginSpringContextFactory;
import com.gameplatform.plugin.extension.GameEnhancementExtension;
import com.gameplatform.plugin.service.impl.PluginFrameworkServiceImpl;
import com.gameplatform.plugin.util.PluginUtils;
import com.gameplatform.schedule.ScheduleManagementService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.pf4j.PluginManager;
import org.pf4j.PluginState;
import org.pf4j.PluginWrapper;

import java.io.ByteArrayInputStream;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 插件提供游戏图标（{@code getPluginIconUrl}）测试。
 *
 * <p>规则：插件存在且 {@code getIcon()} 指向的图标资源在插件 UI 包里**实际存在**时，
 * 返回已放行的插件静态资源 URL；否则返回 null 让调用方回退游戏元数据 iconUrl。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("插件图标 URL 解析")
class PluginFrameworkServiceImplIconTest {

    private static final String PLUGIN_ID = "icon-test-plugin";
    private static final String GAME_CODE = "icongame";

    @Mock
    private PluginManager pluginManager;

    @Mock
    private PluginSpringContextFactory springContextFactory;

    @Spy
    private ObjectMapper objectMapper = new ObjectMapper();

    @Mock
    private ScheduleManagementService scheduleManagementService;

    @InjectMocks
    private PluginFrameworkServiceImpl service;

    @Mock
    private PluginWrapper plugin;

    @Mock
    private GameEnhancementExtension extension;

    @BeforeEach
    void setUp() {
        PluginUtils.invalidateCache(PLUGIN_ID);
        when(plugin.getPluginId()).thenReturn(PLUGIN_ID);
        when(plugin.getPluginState()).thenReturn(PluginState.STARTED);
        when(extension.getGameCode()).thenReturn(GAME_CODE);
        when(extension.getIcon()).thenReturn("assets/icon.png");
        when(pluginManager.getPlugins()).thenReturn(List.of(plugin));
        when(pluginManager.getPlugin(PLUGIN_ID)).thenReturn(plugin);
        when(pluginManager.getExtensions(GameEnhancementExtension.class)).thenReturn(List.of(extension));
        when(pluginManager.getExtensions(GameEnhancementExtension.class, PLUGIN_ID))
                .thenReturn(List.of(extension));
    }

    @AfterEach
    void tearDown() {
        PluginUtils.invalidateCache(PLUGIN_ID);
    }

    @Test
    @DisplayName("插件图标资源存在时返回插件静态资源 URL")
    void returnsPluginIconUrlWhenResourceExists() {
        ClassLoader cl = mock(ClassLoader.class);
        when(plugin.getPluginClassLoader()).thenReturn(cl);
        when(cl.getResourceAsStream("ui/assets/icon.png"))
                .thenReturn(new ByteArrayInputStream(new byte[]{1, 2, 3}));

        String url = service.getPluginIconUrl(GAME_CODE);

        assertEquals("/api/pf4j/plugin/" + GAME_CODE + "/ui/assets/icon.png", url);
    }

    @Test
    @DisplayName("插件图标资源缺失时返回 null（调用方回退元数据图标）")
    void returnsNullWhenResourceMissing() {
        ClassLoader cl = mock(ClassLoader.class);
        when(plugin.getPluginClassLoader()).thenReturn(cl);
        when(cl.getResourceAsStream("ui/assets/icon.png")).thenReturn(null);

        assertNull(service.getPluginIconUrl(GAME_CODE));
    }

    @Test
    @DisplayName("该游戏无插件时返回 null")
    void returnsNullWhenNoPlugin() {
        when(pluginManager.getExtensions(GameEnhancementExtension.class)).thenReturn(Collections.emptyList());

        assertNull(service.getPluginIconUrl(GAME_CODE));
    }

    @Test
    @DisplayName("插件未声明图标（空白）时返回 null")
    void returnsNullWhenIconBlank() {
        when(extension.getIcon()).thenReturn("   ");

        assertNull(service.getPluginIconUrl(GAME_CODE));
    }

    @Test
    @DisplayName("图标路径带前导斜杠也能解析")
    void handlesLeadingSlashIconPath() {
        when(extension.getIcon()).thenReturn("/assets/custom-icon.png");
        ClassLoader cl = mock(ClassLoader.class);
        when(plugin.getPluginClassLoader()).thenReturn(cl);
        when(cl.getResourceAsStream("ui/assets/custom-icon.png"))
                .thenReturn(new ByteArrayInputStream(new byte[]{1}));

        String url = service.getPluginIconUrl(GAME_CODE);

        assertEquals("/api/pf4j/plugin/" + GAME_CODE + "/ui/assets/custom-icon.png", url);
    }

    @Test
    @DisplayName("空 gameCode 安全返回 null")
    void returnsNullForBlankGameCode() {
        assertNull(service.getPluginIconUrl(null));
        assertNull(service.getPluginIconUrl("   "));
    }
}
