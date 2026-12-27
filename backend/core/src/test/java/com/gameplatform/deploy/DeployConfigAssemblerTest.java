package com.gameplatform.deploy;

import com.gameplatform.entity.GameInstance;
import com.gameplatform.entity.GameMetadata;
import com.gameplatform.mapper.GameInstanceMapper;
import com.gameplatform.mapper.GameMetadataMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * 部署配置装配的唯一入口（ADR-0035）。
 *
 * <p>核心断言：**同一实例经两个原入口（按 ID / 按实体）得到完全相同的配置**。
 * 改造前这是两条独立实现，内容不同——经 {@code DeployService} 进来的 10 个调用
 * 拿不到 {@code projectName} / {@code workDir} / {@code containerName} / {@code shortname}
 * / {@code serviceName}，适配器只能用实例 ID 重新推导项目名，对不上真实容器。
 */
@ExtendWith(MockitoExtension.class)
class DeployConfigAssemblerTest {

    @Mock
    private GameInstanceMapper instanceMapper;

    @Mock
    private GameMetadataMapper gameMetadataMapper;

    @Mock
    private com.gameplatform.plugin.service.PluginFrameworkService pluginFrameworkService;

    @InjectMocks
    private DeployConfigAssembler assembler;

    private GameInstance instance;

    @BeforeEach
    void setUp() {
        instance = new GameInstance();
        instance.setId(42L);
        instance.setGameId(7L);
        instance.setGameCode("l4d2");
        instance.setDeployType("docker-compose");
        instance.setInstallPath("/opt/gp/42");

        Map<String, Object> configInfo = new HashMap<>();
        configInfo.put("serviceName", "l4d2");
        configInfo.put("image", "l4d2-pure");
        configInfo.put("tag", "latest");
        // database 是组装产物，不应覆盖模板声明
        configInfo.put("database", Map.of("assembled", true));
        instance.setConfigInfo(configInfo);

        instance.setPortConfig(Map.of("game", 27015));

        Map<String, Object> runtime = new HashMap<>();
        runtime.put("projectName", "game42");
        runtime.put("workDir", "/opt/gp/42");
        runtime.put("containerId", "abc123def456");
        runtime.put("containerName", "l4d2-prod");
        runtime.put("serviceName", "SERVICE_FROM_RUNTIME");
        instance.setRuntimeMetadata(runtime);
    }

    private GameMetadata metadataWithTemplate() {
        GameMetadata game = new GameMetadata();
        game.setId(7L);
        Map<String, Object> deployConfig = new HashMap<>();
        Map<String, Object> composeSection = new HashMap<>();
        composeSection.put("composeTemplate", "services:\n  l4d2:\n    image: ${IMAGE_REPO}\n");
        composeSection.put("variables", List.of(Map.of("name", "IMAGE_REPO", "defaultValue", "x")));
        deployConfig.put("docker-compose", composeSection);
        deployConfig.put("defaultPorts", Map.of("game", 27015, "query", 27018));
        game.setDeployConfig(deployConfig);
        return game;
    }

    @Test
    @DisplayName("两个入口（按 ID / 按实体）产生完全相同的配置")
    void bothEntriesProduceIdenticalConfig() {
        when(instanceMapper.selectById(42L)).thenReturn(instance);
        when(gameMetadataMapper.selectById(7L)).thenReturn(metadataWithTemplate());

        Map<String, Object> byId = assembler.forInstance(42L);
        Map<String, Object> byEntity = assembler.forInstance(instance);

        assertThat(byId).isEqualTo(byEntity);
    }

    @Test
    @DisplayName("runtimeMetadata 的 5 个关键字段被提升到顶层（改造前 DeployService 路径缺这一步）")
    void runtimeMetadataKeysArePromoted() {
        when(gameMetadataMapper.selectById(7L)).thenReturn(metadataWithTemplate());

        Map<String, Object> config = assembler.forInstance(instance);

        assertThat(config).containsEntry("projectName", "game42");
        assertThat(config).containsEntry("workDir", "/opt/gp/42");
        assertThat(config).containsEntry("containerName", "l4d2-prod");
        // 顶层已有 serviceName 时不被 runtimeMetadata 覆盖
        assertThat(config).containsEntry("serviceName", "l4d2");
        // runtimeMetadata 整体也挂上（适配器可能直接读）
        assertThat(config).containsKey("runtimeMetadata");
    }

    @Test
    @DisplayName("serviceName 顶层为空时由 runtimeMetadata 补上")
    void emptyTopLevelValueIsFilledFromMetadata() {
        instance.getConfigInfo().remove("serviceName");
        instance.getConfigInfo().put("serviceName", "");
        when(gameMetadataMapper.selectById(7L)).thenReturn(metadataWithTemplate());

        Map<String, Object> config = assembler.forInstance(instance);

        assertThat(config).containsEntry("serviceName", "SERVICE_FROM_RUNTIME");
    }

    @Test
    @DisplayName("游戏模板与 defaultPorts 被注入（改造前 DeployService 路径缺这一步）")
    void gameTemplateAndDefaultPortsInjected() {
        when(gameMetadataMapper.selectById(7L)).thenReturn(metadataWithTemplate());

        Map<String, Object> config = assembler.forInstance(instance);

        assertThat(config).containsKey("composeTemplate");
        assertThat(config.get("defaultPorts")).isEqualTo(Map.of("game", 27015, "query", 27018));
    }

    @Test
    @DisplayName("configInfo.database 不覆盖模板声明（ADR-0009 变量引用需要保留声明）")
    void databaseAssemblyResultDoesNotClobberDeclaration() {
        when(gameMetadataMapper.selectById(7L)).thenReturn(metadataWithTemplate());

        Map<String, Object> config = assembler.forInstance(instance);

        // 模板里没有 database 声明时，configInfo.database 被跳过 → 键不存在
        assertThat(config).doesNotContainKey("database");
    }

    @Test
    @DisplayName("image:tag 被组合成完整镜像名")
    void imageTagCombined() {
        when(gameMetadataMapper.selectById(7L)).thenReturn(metadataWithTemplate());

        Map<String, Object> config = assembler.forInstance(instance);

        assertThat(config).containsEntry("image", "l4d2-pure:latest");
    }

    @Test
    @DisplayName("portConfig 覆盖模板默认值（端口优先级）")
    void portConfigOverridesTemplateDefaults() {
        when(gameMetadataMapper.selectById(7L)).thenReturn(metadataWithTemplate());

        Map<String, Object> config = assembler.forInstance(instance);

        assertThat(config).containsEntry("game", 27015);
    }

    @Test
    @DisplayName("元数据缺失/异常时降级为空模板，不影响其余字段")
    void missingMetadataDegradesGracefully() {
        when(gameMetadataMapper.selectById(7L)).thenReturn(null);

        Map<String, Object> config = assembler.forInstance(instance);

        assertThat(config).doesNotContainKey("composeTemplate");
        // 实例自身字段仍在
        assertThat(config).containsEntry("installPath", "/opt/gp/42");
        assertThat(config).containsEntry("projectName", "game42");
    }

    @Test
    @DisplayName("实例不存在时返回空 Map（与改造前 DeployService 行为一致）")
    void unknownInstanceReturnsEmptyMap() {
        when(instanceMapper.selectById(999L)).thenReturn(null);

        assertThat(assembler.forInstance(999L)).isEmpty();
    }
}
