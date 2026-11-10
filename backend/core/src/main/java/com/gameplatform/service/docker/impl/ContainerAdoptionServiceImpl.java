package com.gameplatform.service.docker.impl;

import com.gameplatform.adapter.DockerComposeAdapter;
import com.gameplatform.common.exception.BusinessException;
import com.gameplatform.dto.docker.ContainerAdoptDTO;
import com.gameplatform.entity.GameInstance;
import com.gameplatform.entity.GameMetadata;
import com.gameplatform.mapper.GameInstanceMapper;
import com.gameplatform.mapper.GameMetadataMapper;
import com.gameplatform.plugin.listener.PluginLifecycleHook;
import com.gameplatform.adapter.DeployAdapter.DeployType;
import com.gameplatform.service.docker.ContainerAdoptionService;
import com.gameplatform.service.docker.ContainerStatusMapping;
import com.gameplatform.service.docker.DockerContainerService;
import com.gameplatform.vo.docker.ContainerDetailVO;
import com.gameplatform.vo.docker.ContainerListVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 容器认领服务实现（ADR-0023）
 *
 * <p>deployType 探测：以游戏元数据 supportedDeployTypes 为准，Docker 类内按
 * docker > docker-compose > linuxgsm-docker 取优先级；仅支持 compose 的游戏自动落
 * compose，并从容器的 com.docker.compose.* labels 预填 project/workDir/service。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ContainerAdoptionServiceImpl implements ContainerAdoptionService {

    /** 可认领的部署类型：能力来自 DeployType.isAdoptable()（ADR-0023），不在此重列字符串。 */
    private static final List<String> ADOPTABLE_DEPLOY_TYPES =
            Arrays.stream(DeployType.values())
                    .filter(DeployType::isAdoptable)
                    .map(DeployType::getCode)
                    .toList();

    private static final String LABEL_COMPOSE_PROJECT = "com.docker.compose.project";
    private static final String LABEL_COMPOSE_WORKDIR = "com.docker.compose.project.working_dir";
    private static final String LABEL_COMPOSE_SERVICE = "com.docker.compose.service";

    private final DockerContainerService containerService;
    private final GameInstanceMapper instanceMapper;
    private final GameMetadataMapper gameMetadataMapper;
    private final PluginLifecycleHook pluginLifecycleHook;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long adoptContainer(Long hostId, String containerId, ContainerAdoptDTO dto) {
        // 1. 容器必须真实存在（docker inspect，失败抛容器不存在）
        ContainerDetailVO detail = containerService.getContainerDetail(hostId, containerId);

        // 2. 游戏元数据必须存在
        GameMetadata game = gameMetadataMapper.selectById(dto.getGameId());
        if (game == null) {
            throw new BusinessException("游戏不存在");
        }

        // 3. 同主机实例名唯一（与 createInstance 一致：清理逻辑删除残留后放行）
        GameInstance exist = instanceMapper.selectByHostIdAndInstanceName(hostId, dto.getInstanceName());
        if (exist != null) {
            if (exist.getDeleted() != null && exist.getDeleted() == 1) {
                log.warn("[Adopt] 逻辑删除残留实例，物理清除以释放实例名: id={}, name={}",
                        exist.getId(), exist.getInstanceName());
                instanceMapper.physicalDeleteById(exist.getId());
            } else {
                throw new BusinessException("该主机下实例名称「" + dto.getInstanceName() + "」已存在，请更换名称后重试");
            }
        }

        // 4. deployType 探测 + compose 字段解析
        String deployType = resolveDeployType(game, dto);
        Map<String, Object> runtimeMetadata = buildRuntimeMetadata(detail, dto, deployType);

        // 5. 构建实例：跳过部署，初始状态取容器实际状态
        GameInstance instance = new GameInstance();
        instance.setInstanceName(dto.getInstanceName());
        instance.setHostId(hostId);
        instance.setGameId(dto.getGameId());
        instance.setGameCode(game.getGameCode());
        instance.setDeployType(deployType);
        Map<String, Object> configInfo = buildConfigInfo(game, dto, deployType, detail);
        instance.setPortConfig(resolvePortConfig(game, deployType, detail, configInfo));
        instance.setConfigInfo(configInfo);
        instance.setRuntimeMetadata(runtimeMetadata);
        // 初始状态走唯一映射（ADR-0033）：认领一个 dead 容器不应得到「运行中」
        instance.setRunStatus(ContainerStatusMapping.codeOf(detail.getStatus()));
        instance.setOnlinePlayers(0);
        instance.setRemark(firstNonBlank(dto.getRemark(),
                "容器认领 " + detail.getContainerName() + " @ " + LocalDateTime.now()));

        try {
            instanceMapper.insert(instance);
        } catch (org.springframework.dao.DuplicateKeyException e) {
            throw new BusinessException("该主机下实例名称「" + dto.getInstanceName() + "」已存在，请更换名称后重试");
        }

        // 6. 插件实例创建钩子（与常规创建一致，异常不影响认领）
        try {
            pluginLifecycleHook.executeInstanceCreateHooks(instance.getId(), game.getGameCode(), configInfo);
        } catch (Exception e) {
            log.warn("[Adopt] 插件实例创建钩子执行异常，不影响认领: instanceId={}", instance.getId(), e);
        }

        log.info("[Adopt] 容器认领成功: hostId={}, container={}, instanceId={}, deployType={}, runStatus={}",
                hostId, detail.getContainerName(), instance.getId(), deployType, instance.getRunStatus());
        return instance.getId();
    }

    /** deployType 解析：显式指定须在游戏支持列表内且为 Docker 类；缺省按优先级探测 */
    private String resolveDeployType(GameMetadata game, ContainerAdoptDTO dto) {
        List<String> supported = game.getSupportedDeployTypes();
        if (dto.getDeployType() != null && !dto.getDeployType().isBlank()) {
            String t = dto.getDeployType();
            if (!ADOPTABLE_DEPLOY_TYPES.contains(t)) {
                throw new BusinessException("认领仅支持 Docker 类部署方式（docker/docker-compose/linuxgsm-docker）");
            }
            if (supported != null && !supported.isEmpty() && !supported.contains(t)) {
                throw new BusinessException("游戏「" + game.getGameName() + "」不支持部署方式 " + t);
            }
            return t;
        }
        for (String t : ADOPTABLE_DEPLOY_TYPES) {
            if (supported != null && supported.contains(t)) {
                return t;
            }
        }
        throw new BusinessException("游戏「" + game.getGameName() + "」元数据不支持任何 Docker 类部署方式，无法认领容器");
    }

    /** runtime_metadata：容器标识 + adopted 标记 + compose 字段（labels 预填，缺失则要求显式提供） */
    private Map<String, Object> buildRuntimeMetadata(ContainerDetailVO detail, ContainerAdoptDTO dto, String deployType) {
        Map<String, Object> runtime = new LinkedHashMap<>();
        runtime.put("containerId", detail.getContainerId());
        runtime.put("containerName", detail.getContainerName());
        runtime.put(ADOPTED_FLAG_KEY, true);
        runtime.put("adoptedAt", LocalDateTime.now().toString());

        if (isComposeDeploy(deployType)) {
            String workDir = firstNonBlank(dto.getWorkDir(), label(detail, LABEL_COMPOSE_WORKDIR));
            String projectName = firstNonBlank(dto.getProjectName(), label(detail, LABEL_COMPOSE_PROJECT));
            String serviceName = firstNonBlank(dto.getServiceName(), label(detail, LABEL_COMPOSE_SERVICE));
            if (workDir == null || projectName == null) {
                throw new BusinessException("docker-compose 认领需要 compose 项目名与工作目录："
                        + "容器 labels 未携带且未手动填写，请在认领对话框中补充");
            }
            runtime.put("workDir", workDir);
            runtime.put("projectName", projectName);
            if (serviceName != null) {
                runtime.put("serviceName", serviceName);
            }
        }
        return runtime;
    }

    /**
     * 认领配置沿用部署向导的变量契约：
     * 用户输入 &gt; 容器实际环境变量 &gt; 游戏变量默认值。
     * configInfo.database 再按游戏元数据声明统一装配，供插件直接解析。
     */
    private Map<String, Object> buildConfigInfo(GameMetadata game, ContainerAdoptDTO dto,
                                                String deployType, ContainerDetailVO detail) {
        Map<String, Object> deployConfig = deployTypeConfig(game, deployType);
        Map<String, Object> configInfo = new LinkedHashMap<>();
        configInfo.putAll(resolveDeployVariables(deployConfig, dto.getConfigInfo(),
                detail.getEnv(), detail.getPorts(), game.getDefaultPort()));
        if (dto.getConfigInfo() != null) {
            dto.getConfigInfo().forEach(configInfo::putIfAbsent);
        }

        // 容器内工作目录是文件服务路由契约，不能复用 compose 的宿主机 workDir。
        String containerWorkDir = firstNonBlank(dto.getContainerWorkDir(),
                gameWorkingDir(game, deployType));
        if (containerWorkDir != null) {
            configInfo.put("containerWorkDir", containerWorkDir);
        }

        if (isComposeDeploy(deployType)) {
            Map<String, Object> assemblyConfig = new LinkedHashMap<>(deployConfig);
            assemblyConfig.putAll(configInfo);
            Map<String, Object> databaseInfo = DockerComposeAdapter.assembleDatabaseConfig(assemblyConfig);
            if (databaseInfo != null) {
                configInfo.put("database", databaseInfo);
            }
        }
        return configInfo;
    }

    private String gameWorkingDir(GameMetadata game, String deployType) {
        Object workingDir = deployTypeConfig(game, deployType).get("workingDir");
        return workingDir instanceof String value && !value.isBlank() ? value : null;
    }

    private Map<String, Object> deployTypeConfig(GameMetadata game, String deployType) {
        if (game.getDeployConfig() == null) {
            return Map.of();
        }
        Object config = game.getDeployConfig().get(deployType);
        if (!(config instanceof Map<?, ?> map)) {
            return Map.of();
        }
        Map<String, Object> result = new LinkedHashMap<>();
        map.forEach((key, value) -> result.put(Objects.toString(key), value));
        result.computeIfPresent("variables", (key, value) -> value instanceof List<?>
                || value instanceof Map<?, ?> ? variableDefinitions(value) : value);
        result.computeIfPresent("database", (key, value) -> value instanceof Map<?, ?>
                ? jsonObject(value) : value);
        return result;
    }

    private Map<String, Object> jsonObject(Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            return null;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        map.forEach((key, item) -> result.put(Objects.toString(key), item));
        return result;
    }

    private Map<String, Object> resolveDeployVariables(Map<String, Object> deployConfig,
                                                       Map<String, Object> submitted,
                                                       List<String> env,
                                                       List<ContainerListVO.PortMapping> ports,
                                                       Integer gamePort) {
        Map<String, Object> result = new LinkedHashMap<>();
        List<?> variables = variableDefinitions(deployConfig.get("variables"));
        if (variables == null) {
            return result;
        }

        Map<String, String> containerEnv = parseContainerEnv(env);
        for (Object item : variables) {
            if (!(item instanceof Map<?, ?> variable)) {
                continue;
            }
            String name = Objects.toString(variable.get("name"), null);
            if (name == null || name.isBlank()) {
                continue;
            }
            boolean required = Boolean.TRUE.equals(variable.get("required"));
            Object submittedValue = submitted != null ? submitted.get(name) : null;
            Object value = submittedValue;
            Object databasePort = resolveDatabasePortVariable(deployConfig, name, ports, gamePort);
            if (isBlank(submittedValue) && databasePort != null) {
                value = databasePort;
            }
            if (isBlank(value)) {
                value = containerEnv.get(name);
            }
            if (isBlank(value)) {
                value = variable.get("defaultValue");
            }
            if (isBlank(value) && required) {
                throw new BusinessException("认领配置缺少必填部署变量：" + name);
            }
            if (!isBlank(value)) {
                result.put(name, value);
            }
        }
        return result;
    }

    private List<?> variableDefinitions(Object variablesObj) {
        if (variablesObj instanceof List<?> variables) {
            return variables;
        }
        if (variablesObj instanceof Map<?, ?> variables
                && variables.values().stream().allMatch(item -> item instanceof Map<?, ?>)) {
            return variables.entrySet().stream()
                    .sorted(Comparator.comparing(entry -> Objects.toString(entry.getKey()), this::compareNumericKeys))
                    .map(Map.Entry::getValue)
                    .toList();
        }
        return null;
    }

    private int compareNumericKeys(String left, String right) {
        try {
            return Integer.compare(Integer.parseInt(left), Integer.parseInt(right));
        } catch (NumberFormatException e) {
            return left.compareTo(right);
        }
    }

    /**
     * Compose 的 ${VAR} 可能只用于宿主机端口映射，不会进入容器环境。
     * 此时仅当 database.portVar 指向该变量，且端口映射能唯一确定宿主机端口时才回填。
     */
    private Object resolveDatabasePortVariable(Map<String, Object> deployConfig, String variableName,
                                               List<ContainerListVO.PortMapping> ports,
                                               Integer gamePort) {
        if (!(deployConfig.get("database") instanceof Map<?, ?> database)
                || !variableName.equals(Objects.toString(database.get("portVar"), null))
                || ports == null) {
            return null;
        }
        Integer resolvedPort = null;
        Integer containerPort = database.get("containerPort") instanceof Number number
                ? number.intValue() : null;
        if (containerPort == null) {
            return null;
        }
        for (ContainerListVO.PortMapping port : ports) {
            if (port.getHostPort() == null || port.getHostPort() <= 0) {
                continue;
            }
            if (!containerPort.equals(port.getContainerPort())) {
                continue;
            }
            if (gamePort != null && gamePort.equals(port.getContainerPort())) {
                continue;
            }
            if (resolvedPort != null && !resolvedPort.equals(port.getHostPort())) {
                return null;
            }
            resolvedPort = port.getHostPort();
        }
        return resolvedPort;
    }

    private Map<String, String> parseContainerEnv(List<String> env) {
        Map<String, String> result = new LinkedHashMap<>();
        if (env == null) {
            return result;
        }
        for (String item : env) {
            if (item == null) {
                continue;
            }
            int separator = item.indexOf('=');
            if (separator > 0) {
                result.put(item.substring(0, separator), item.substring(separator + 1));
            }
        }
        return result;
    }

    private boolean isBlank(Object value) {
        return value == null || value.toString().isBlank();
    }

    /**
     * portConfig 使用容器实际映射：主端口取 game 默认映射，声明了数据库端口的游戏
     * 再按 database.port 补齐 mysql。缺省回退游戏默认端口。
     */
    private Map<String, Object> resolvePortConfig(GameMetadata game, String deployType,
                                                   ContainerDetailVO detail,
                                                   Map<String, Object> configInfo) {
        Map<String, Object> portConfig = new LinkedHashMap<>();
        Integer mainPort = null;
        List<ContainerListVO.PortMapping> ports = detail.getPorts();
        if (ports != null) {
            for (ContainerListVO.PortMapping pm : ports) {
                if (pm.getHostPort() != null && pm.getHostPort() > 0
                        && Integer.valueOf(game.getDefaultPort()).equals(pm.getContainerPort())) {
                    mainPort = pm.getHostPort();
                    break;
                }
            }
            if (mainPort == null) {
                for (ContainerListVO.PortMapping pm : ports) {
                    if (pm.getHostPort() != null && pm.getHostPort() > 0) {
                        mainPort = pm.getHostPort();
                        break;
                    }
                }
            }
        }
        if (mainPort == null) {
            mainPort = game.getDefaultPort();
        }
        if (mainPort != null) {
            portConfig.put("game", mainPort);
        }
        boolean hasDatabaseDeclaration =
                deployTypeConfig(game, deployType).get("database") instanceof Map<?, ?>;
        Object databasePort = hasDatabaseDeclaration
                && configInfo.get("database") instanceof Map<?, ?> database
                ? database.get("port") : null;
        if (databasePort != null) {
            portConfig.put("mysql", databasePort);
        }
        return portConfig;
    }

    private String label(ContainerDetailVO detail, String key) {
        if (detail.getLabels() == null) {
            return null;
        }
        String v = detail.getLabels().get(key);
        return (v == null || v.isBlank()) ? null : v;
    }

    private String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) return a;
        if (b != null && !b.isBlank()) return b;
        return null;
    }

    /** 是否 docker-compose 部署（认领时决定是否解析 compose labels）。 */
    private static boolean isComposeDeploy(String deployType) {
        return DeployType.fromCode(deployType) == DeployType.DOCKER_COMPOSE;
    }
}
