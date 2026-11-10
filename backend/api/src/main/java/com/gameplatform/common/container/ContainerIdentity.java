package com.gameplatform.common.container;

import java.util.List;
import java.util.Map;

/**
 * 「这个实例的容器是谁」的唯一所有者。
 *
 * <p>这条规则原来散在四个读者各自的脑子里，各写一份阶梯：
 * <ul>
 *   <li>{@code ContainerIdResolver}（core）—— 三层阶梯 + 远端查询</li>
 *   <li>{@code DockerInstanceSyncStrategy}（core）—— 容器 ID / 容器名 / 项目前缀 / 多字段</li>
 *   <li>{@code ContainerAdoptionServiceImpl}（core）—— 相反顺序：live 优先</li>
 *   <li>{@code RestartService}（plugin-l4d2）—— 又一次自己拼 containerId → 容器名</li>
 * </ul>
 * 顺带：容器名字段存在 {@code containerName} / {@code CONTAINER_NAME} / {@code container_name}
 * 三种拼法，四处各带一条自己的兜底链在猜。
 *
 * <p>本类放在 {@code api} 模块而不是 {@code core}：插件侧（RestartService 等）也要用，
 * 而插件不能依赖 {@code core}（ADR-0002）。因此这里**只做纯计算**，不碰 SSH/数据库。
 * 需要远端查询的部分（{@code docker ps}）留在调用方，查询结果作为入参传进来。
 *
 * <h3>阶梯（只有这一份）</h3>
 * <ol>
 *   <li>{@code runtimeMetadata.containerId} —— 部署/同步写回的真实容器 ID</li>
 *   <li>{@code containerName}（三种拼法归一后）</li>
 *   <li>{@code docker} 类的默认命名 {@code game-instance-{id}}</li>
 *   <li>{@code docker-compose} 的项目名前缀 {@code {projectName}_}</li>
 * </ol>
 *
 * <p>「容器状态 → 实例状态」是同一族的第二条规则，因依赖 {@code InstanceStatus}
 * （住在 core）而留在 {@code com.gameplatform.service.docker.ContainerStatusMapping}。
 * 两条规则同记于 ADR-0033。
 */
public final class ContainerIdentity {

    /** docker 部署方式的容器默认命名前缀（DockerAdapter 部署时写入）。 */
    private static final String DEFAULT_CONTAINER_NAME_PREFIX = "game-instance-";

    /** 容器 ID 形态：12 或 64 位十六进制。 */
    private static final java.util.regex.Pattern CONTAINER_ID_PATTERN =
            java.util.regex.Pattern.compile("[0-9a-fA-F]{12,64}");

    /** 容器名的三种历史拼法，归一顺序固定：驼峰 → 大写下划线 → 小写下划线。 */
    private static final List<String> CONTAINER_NAME_KEYS =
            List.of("containerName", "CONTAINER_NAME", "container_name");

    private ContainerIdentity() {
    }

    // ==================== 容器名归一 ====================

    /**
     * 从元数据取容器名，兼容三种拼法。
     *
     * <p>全仓库唯一认得三种拼法的地方。调用方不要再自带兜底链。
     *
     * @param metadata 合并后的元数据（configInfo + runtimeMetadata）
     * @return 容器名；都没有则 null
     */
    public static String containerNameOf(Map<String, Object> metadata) {
        return pickFirstNonBlank(metadata, CONTAINER_NAME_KEYS);
    }

    /**
     * 逐层归一：运行时写入优先 → 显式配置 → docker 类默认命名。
     *
     * @param metadata   合并后的元数据
     * @param deployType 部署类型
     * @param instanceId 实例 ID（用于 docker 类默认命名）
     * @return 容器名；无法得出则 null
     */
    public static String containerNameOf(Map<String, Object> metadata, String deployType, Long instanceId) {
        Object runtimeName = metadata == null ? null : metadata.get("containerName");
        if (runtimeName instanceof String s && !s.isBlank()) {
            return s;
        }
        String configured = containerNameOf(metadata);
        if (configured != null) {
            return configured;
        }
        if (isDockerRunDeploy(deployType) && instanceId != null) {
            return DEFAULT_CONTAINER_NAME_PREFIX + instanceId;
        }
        return null;
    }

    // ==================== 容器 ID ====================

    /**
     * 取元数据中记录的容器 ID（不触发远端查询）。
     *
     * @param metadata 合并后的元数据
     * @return 容器 ID；缺失或空白则 null
     */
    public static String recordedContainerId(Map<String, Object> metadata) {
        if (metadata == null) {
            return null;
        }
        Object value = metadata.get("containerId");
        if (value == null) {
            return null;
        }
        String s = String.valueOf(value).trim();
        return s.isEmpty() ? null : s;
    }

    /**
     * 容器 ID 匹配：完整 ID 与短 ID 互为前缀。
     *
     * <p>{@code docker ps} 默认输出 12 位短 ID，而 runtimeMetadata 可能存 64 位完整 ID，
     * 因此不能只做字符串相等。
     */
    public static boolean containerIdMatches(String expected, String actual) {
        if (expected == null || actual == null) {
            return false;
        }
        String e = expected.trim().toLowerCase();
        String a = actual.trim().toLowerCase();
        if (e.isEmpty() || a.isEmpty()) {
            return false;
        }
        return e.equals(a) || e.startsWith(a) || a.startsWith(e);
    }

    /**
     * 看起来像容器 ID 吗（12–64 位十六进制）。
     *
     * <p>用于识别「installPath 存的其实是容器 ID」这种历史写法，避免把普通路径误当容器标识。
     */
    public static boolean looksLikeContainerId(String value) {
        return value != null && CONTAINER_ID_PATTERN.matcher(value.trim()).matches();
    }

    /**
     * 判断某个真实容器是否就是这个实例的容器（「容器列表 ↔ 实例」反查）。
     *
     * <p>按阶梯逐级尝试：ID 互匹配 → 容器名相等 → compose 项目名前缀 → docker 类默认命名。
     *
     * @param metadata          合并后的元数据
     * @param deployType        部署类型
     * @param instanceId        实例 ID
     * @param projectName       compose 项目名（可空）
     * @param realContainerId   真实容器 ID
     * @param realContainerName 真实容器名
     * @return 是同一容器则 true
     */
    public static boolean matchesContainer(Map<String, Object> metadata,
                                           String deployType,
                                           Long instanceId,
                                           String projectName,
                                           String realContainerId,
                                           String realContainerName) {
        if (containerIdMatches(recordedContainerId(metadata), realContainerId)) {
            return true;
        }

        String expectedName = containerNameOf(metadata, deployType, instanceId);
        if (expectedName != null && expectedName.equals(realContainerName)) {
            return true;
        }

        // compose 容器名规范 {projectName}_{service}_{n}：项目名前缀是重建后仍稳定的识别依据
        if ("docker-compose".equals(deployType) && projectName != null && !projectName.isBlank()
                && realContainerName != null && realContainerName.startsWith(projectName + "_")) {
            return true;
        }

        // docker 类默认命名兜底（显式配置缺失时）
        return isDockerRunDeploy(deployType) && instanceId != null
                && (DEFAULT_CONTAINER_NAME_PREFIX + instanceId).equals(realContainerName);
    }

    /**
     * 编排项目名：显式 {@code projectName} 优先，否则 {@code {prefix}{instanceId}}。
     *
     * <p>compose 项目名是「容器重建后仍然稳定」的识别依据，各适配器与解析器都依赖它。
     *
     * @param metadata     合并后的元数据
     * @param prefix       风味前缀（docker-compose 为 {@code game}，LinuxGSM 为 {@code lgsm}）
     * @param instanceId   实例 ID
     * @return 项目名；无法得出则 null
     */
    public static String projectNameOf(Map<String, Object> metadata, String prefix, Long instanceId) {
        if (metadata != null) {
            Object value = metadata.get("projectName");
            if (value != null) {
                String s = String.valueOf(value).trim();
                if (!s.isEmpty()) {
                    return s;
                }
            }
        }
        return instanceId == null ? null : prefix + instanceId;
    }

    // ==================== 内部 ====================

    private static boolean isDockerRunDeploy(String deployType) {
        return "docker".equals(deployType);
    }

    private static String pickFirstNonBlank(Map<String, Object> map, List<String> keys) {
        if (map == null) {
            return null;
        }
        for (String key : keys) {
            Object v = map.get(key);
            if (v == null) {
                continue;
            }
            String s = String.valueOf(v).trim();
            if (!s.isEmpty()) {
                return s;
            }
        }
        return null;
    }
}
