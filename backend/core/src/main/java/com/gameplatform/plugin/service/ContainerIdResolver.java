package com.gameplatform.plugin.service;

import com.gameplatform.adapter.DeployAdapter.DeployType;
import com.gameplatform.common.container.ContainerIdentity;
import com.gameplatform.hostaccess.CommandResult;
import com.gameplatform.hostaccess.RemoteHost;
import com.gameplatform.vo.InstanceVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 容器标识解析器（实例 → 容器 ID/名称）——**唯一入口**。
 *
 * <p>本类只做「需要远端查询」的那一半：对 {@code docker-compose} 实例，
 * 容器重建后 ID 会变，必须实时查一次。身份阶梯本身
 * （containerId → 容器名三拼法 → docker 类默认命名 → compose 项目前缀）
 * 归 {@link ContainerIdentity} 所有，本类不再自带一份。
 *
 * <p>调用方在使用前应把 {@code configInfo} 与 {@code runtimeMetadata} 合并成一个 Map：
 * runtimeMetadata 先铺底、configInfo 后覆盖（与文件管理的既有顺序一致）。
 *
 * @see ContainerIdentity
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ContainerIdResolver {

    private final RemoteHost remoteHost;

    /**
     * 解析实例对应的容器标识（ID 或名称）。
     *
     * <p>顺序：
     * <ol>
     *   <li>{@code docker} / {@code linuxgsm-docker}：containerId 优先（docker run 后 ID 稳定），
     *       其次容器名，最后 docker 类默认命名</li>
     *   <li>{@code docker-compose}：实时 {@code compose ps} 查询（容器重建后 ID 会变），
     *       查询失败回退容器名，再回退缓存的 containerId</li>
     * </ol>
     *
     * @param instance 实例
     * @param metadata 合并后的元数据（configInfo + runtimeMetadata）
     * @return 容器 ID 或容器名
     * @throws IllegalStateException 无法解析（非 docker 类部署 / 容器未运行 / 信息缺失）
     */
    public String resolve(InstanceVO instance, Map<String, Object> metadata) {
        String deployType = instance.getDeployType();

        DeployType type = classifyOrNull(deployType);
        if (type == DeployType.DOCKER || type == DeployType.LINUX_GSM_DOCKER) {
            return requireResolved(resolveWithoutQuery(instance, metadata), instance, deployType);
        }

        if (type == DeployType.DOCKER_COMPOSE) {
            String discovered = queryComposeContainer(instance, metadata);
            if (discovered != null) {
                return discovered;
            }
            // 动态查询失败/容器未运行：回退容器名（compose 可能显式 container_name，
            // 此时项目名前缀查询无匹配；容器名在重建后稳定，可直接交给 docker exec 解析）
            String containerName = ContainerIdentity.containerNameOf(metadata);
            if (containerName != null) {
                return containerName;
            }
            return requireResolved(
                    ContainerIdentity.recordedContainerId(metadata), instance, deployType);
        }

        throw new IllegalStateException("不支持的部署类型: " + deployType);
    }

    /**
     * 不触发远端查询的解析（{@code docker} / {@code linuxgsm-docker} 足够）。
     *
     * @param instance 实例
     * @param metadata 合并后的元数据
     * @return 容器标识；无法解析则 null
     */
    public String resolveWithoutQuery(InstanceVO instance, Map<String, Object> metadata) {
        String recorded = ContainerIdentity.recordedContainerId(metadata);
        if (recorded != null) {
            return recorded;
        }
        return ContainerIdentity.containerNameOf(metadata, instance.getDeployType(), instance.getId());
    }

    /**
     * 解析容器名：兼容 {@code containerName} / {@code CONTAINER_NAME} / {@code container_name}。
     *
     * @param metadata 合并后的元数据
     * @return 容器名；都没有则 null
     */
    public String resolveContainerName(Map<String, Object> metadata) {
        return ContainerIdentity.containerNameOf(metadata);
    }

    /** 查询 compose 项目当前的真实容器 ID。查不到返回 null，由调用方决定回退。 */
    private String queryComposeContainer(InstanceVO instance, Map<String, Object> metadata) {
        // projectName 限定精确识别：避免多项目同名容器（CONTAINER_NAME=l4d2）误匹配。
        // 优先 runtimeMetadata.projectName，缺失时按实例 ID 推导 game{id}
        String projectName = ContainerIdentity.projectNameOf(metadata, "game", instance.getId());
        String serviceName = stringOf(metadata, "serviceName");
        String workDir = stringOf(metadata, "workDir");

        String cmd;
        if (serviceName != null) {
            // compose 项目名可由 -p 指定，但 compose 文件仍需在 workDir 定位；
            // 宿主机重启后容器 ID 尚未回写时，必须靠该查询重新发现当前容器。
            String composePs = "docker compose -p " + shellQuote(projectName)
                    + " ps -q " + shellQuote(serviceName);
            cmd = workDir != null
                    ? "cd " + shellQuote(workDir) + " && " + composePs
                    : composePs;
        } else {
            // 项目前缀精确匹配（compose 容器名规范：{projectName}_{service}_{n}）
            cmd = "docker ps -q -f name=" + shellQuote(projectName + "_");
        }

        CommandResult r = remoteHost.exec(instance.getHostId(), cmd);
        if (r.getExitCode() != 0) {
            return null;
        }
        String output = r.getOutput() == null ? "" : r.getOutput().trim();
        if (output.isEmpty()) {
            return null;
        }
        String[] lines = output.split("\n");
        if (lines.length > 1) {
            throw new IllegalStateException("容器 ID 不唯一，匹配到 " + lines.length + " 个容器");
        }
        return lines[0].trim();
    }

    private String requireResolved(String resolved, InstanceVO instance, String deployType) {
        if (resolved != null && !resolved.isBlank()) {
            return resolved;
        }
        throw new IllegalStateException(
                deployType + " 实例缺少 containerId/containerName: " + instance.getId());
    }

    private String stringOf(Map<String, Object> map, String key) {
        Object v = map == null ? null : map.get(key);
        if (v == null) {
            return null;
        }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    /** 归一部署类型；未知值返回 null（本类对未知类型走「不支持」分支，不抛异常）。 */
    private static DeployType classifyOrNull(String deployType) {
        if (deployType == null || deployType.isBlank()) {
            return DeployType.LINUX_GSM;
        }
        if ("native".equalsIgnoreCase(deployType)) {
            return DeployType.LINUX_GSM;
        }
        return DeployType.fromCode(deployType);
    }

    /** POSIX shell 单引号转义，避免项目名/路径中的空格或引号改变命令结构。 */
    private String shellQuote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }
}
