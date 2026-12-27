package com.gameplatform.deploy;

import com.gameplatform.entity.GameInstance;
import com.gameplatform.entity.GameMetadata;
import com.gameplatform.mapper.GameInstanceMapper;
import com.gameplatform.mapper.GameMetadataMapper;
import com.gameplatform.plugin.extension.DeployConfigDeclaration;
import com.gameplatform.plugin.extension.GameEnhancementExtension;
import com.gameplatform.plugin.service.PluginFrameworkService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 部署配置的**唯一装配点**。
 *
 * <p>改造前有两条装配路径，内容不同：
 *
 * <table border="1">
 *   <caption>两条装配路径的差异（改造前）</caption>
 *   <tr><th>装配点</th><th>内容</th></tr>
 *   <tr><td>{@code InstanceServiceImpl.buildDeployConfig}（14 处调用）</td>
 *       <td>游戏元数据模板 + defaultPorts + configInfo + portConfig + 实例元数据 + runtimeMetadata 提升</td></tr>
 *   <tr><td>{@code DeployService.getInstanceConfig}（10 处调用）</td>
 *       <td>只有 configInfo + portConfig</td></tr>
 * </table>
 *
 * <p>后果不是「少几个键」那么简单：经 {@code DeployService} 进来的 10 个调用
 * （uninstall / start / stop / restart / getStatus / getLogs / executeCommand / backup / restore / update）
 * 拿不到 {@code projectName} / {@code workDir} / {@code containerName} / {@code shortname} / {@code serviceName}，
 * 因为这些值部署时只写进 {@code runtimeMetadata}，必须显式提升到顶层适配器才看得见。
 * 缺了它们，compose 适配器只能用实例 ID 重新推导项目名，对不上真实容器。
 *
 * <p>本类把这条规则收成一份：**任何要调适配器的地方都从这里取配置**。
 *
 * @see <a href="file:../../../../../../../docs/design/adr/0035-deploy-config-assembly.md">ADR-0035</a>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DeployConfigAssembler {

    private final GameInstanceMapper instanceMapper;
    private final GameMetadataMapper gameMetadataMapper;
    private final PluginFrameworkService pluginFrameworkService;

    /**
     * 按实例 ID 装配（供 {@code DeployService} 等手头只有 ID 的调用方使用）。
     *
     * @param instanceId 实例 ID
     * @return 装配后的配置；实例不存在时返回空 Map（与改造前行为一致）
     */
    public Map<String, Object> forInstance(Long instanceId) {
        GameInstance instance = instanceMapper.selectById(instanceId);
        if (instance == null) {
            return new HashMap<>();
        }
        return forInstance(instance);
    }

    /**
     * 按已加载的实例装配（供 {@code InstanceServiceImpl} 等已持有实体的调用方使用，免二次查询）。
     *
     * <p>优先级：游戏元数据部署模板（最低） &lt; {@code configInfo} &lt; {@code portConfig}
     * &lt; 实例字段（最高）。
     *
     * @param instance 实例
     * @return 装配后的配置（新 Map，调用方可自由修改）
     */
    public Map<String, Object> forInstance(GameInstance instance) {
        Map<String, Object> config = new HashMap<>();

        // 1. 部署类型模板：插件声明的部署配置优先（整节替换），否则回退游戏元数据 deployConfig 的同名节。
        //    纯元数据 yml（编排归插件）时元数据没有该 deployType 节，也必须能拿到插件声明的 composeTemplate。
        try {
            GameMetadata game = gameMetadataMapper.selectById(instance.getGameId());
            if (game != null) {
                String deployType = instance.getDeployType();
                Map<String, Object> typeConfig = findPluginDeployConfig(game.getGameCode(), deployType);
                if (typeConfig == null && game.getDeployConfig() != null
                        && deployType != null && !deployType.isEmpty()) {
                    Object raw = game.getDeployConfig().get(deployType);
                    if (raw instanceof Map<?, ?> rawMap) {
                        typeConfig = new HashMap<>();
                        for (Map.Entry<?, ?> e : rawMap.entrySet()) {
                            typeConfig.put(String.valueOf(e.getKey()), e.getValue());
                        }
                    }
                }
                if (typeConfig != null) {
                    config.putAll(typeConfig);
                }
                // defaultPorts：适配器据此判断用户是否改了端口（决定要不要注入端口映射）
                if (game.getDeployConfig() != null) {
                    Object defaultPorts = game.getDeployConfig().get("defaultPorts");
                    if (defaultPorts instanceof Map) {
                        config.put("defaultPorts", defaultPorts);
                    }
                }
            }
        } catch (Exception e) {
            log.warn("从游戏元数据注入部署模板失败: instanceId={}, gameId={}",
                    instance.getId(), instance.getGameId(), e);
        }

        // 2. 实例 configInfo（用户配置，覆盖模板默认值）
        // database 例外：它是部署/更新时按声明组装的产物（ADR-0009），此处保留模板里的
        // database 声明（含 portVar/passwordVar），否则旧组装结果会覆盖声明、变量引用解析不出来
        if (instance.getConfigInfo() != null) {
            instance.getConfigInfo().forEach((k, v) -> {
                if (!"database".equals(k)) {
                    config.put(k, v);
                }
            });
        }

        // 3. 实例 portConfig（端口配置）
        if (instance.getPortConfig() != null) {
            config.putAll(instance.getPortConfig());
        }

        // 4. 实例字段
        config.put("installPath", instance.getInstallPath());
        config.put("instanceId", instance.getId());
        config.put("gameCode", instance.getGameCode());

        // 5. 运行时元数据：整体挂上，并把关键字段提升到顶层
        // 这些值（projectName/workDir/containerName/shortname/serviceName）在 preDeploy 中
        // 展开 ~ 之后只写进 runtimeMetadata，没有回写 configInfo；不提升的话适配器看不到，
        // 只能用实例 ID 重新推导，对不上真实容器。
        if (instance.getRuntimeMetadata() != null) {
            Map<String, Object> metadata = instance.getRuntimeMetadata();
            config.put("runtimeMetadata", metadata);
            promoteMetadataIfAbsent(config, metadata, "projectName");
            promoteMetadataIfAbsent(config, metadata, "workDir");
            promoteMetadataIfAbsent(config, metadata, "containerName");
            promoteMetadataIfAbsent(config, metadata, "shortname");
            promoteMetadataIfAbsent(config, metadata, "serviceName");
        }

        // 6. 组合完整镜像名（image:tag）
        Object image = config.get("image");
        Object tag = config.get("tag");
        if (image instanceof String imageStr && !imageStr.isEmpty()
                && tag instanceof String tagStr && !tagStr.isEmpty()
                && !imageStr.contains(":")) {
            config.put("image", imageStr + ":" + tagStr);
        }

        log.debug("装配部署配置完成: instanceId={}, deployType={}, image={}",
                instance.getId(), instance.getDeployType(), config.get("image"));
        return config;
    }

    /**
     * 读取插件声明的部署配置（整节）；无插件 / 未声明该 deployType 时返回 null。
     */
    private Map<String, Object> findPluginDeployConfig(String gameCode, String deployType) {
        if (gameCode == null || gameCode.isBlank() || deployType == null || deployType.isBlank()) {
            return null;
        }
        try {
            GameEnhancementExtension ext = pluginFrameworkService.getExtensionByGameCode(gameCode);
            if (ext == null) {
                return null;
            }
            List<DeployConfigDeclaration> decls = ext.getDeployConfigs();
            if (decls == null) {
                return null;
            }
            for (DeployConfigDeclaration decl : decls) {
                if (deployType.equals(decl.deployType()) && decl.config() != null) {
                    return decl.config();
                }
            }
        } catch (Exception e) {
            log.warn("读取插件声明的部署配置失败: gameCode={}, deployType={}, err={}",
                    gameCode, deployType, e.getMessage());
        }
        return null;
    }

    /**
     * 把 runtimeMetadata 的字段提升到 config 顶层（仅当顶层不存在或为空串）。
     */
    private void promoteMetadataIfAbsent(Map<String, Object> config, Map<String, Object> metadata, String key) {
        if (metadata == null || !metadata.containsKey(key)) {
            return;
        }
        Object existing = config.get(key);
        if (existing == null || (existing instanceof String s && s.isEmpty())) {
            config.put(key, metadata.get(key));
        }
    }
}
