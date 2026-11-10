package com.gameplatform.rcon;

import com.gameplatform.adapter.DeployAdapter.DeployType;
import com.gameplatform.vo.HostVO;
import com.gameplatform.vo.InstanceVO;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;

/**
 * RCON 连接端点解析器（ADR-0016）。
 * <p>
 * 纯逻辑单元，从 InstanceVO + HostVO 解析出 (host, port, password)。
 * 主应用契约只认标准键：{@code configInfo.rconPort}（缺省 27015，portConfig.rcon
 * 为端口映射记录时可兜底）与 {@code configInfo.rconPassword}。游戏专属键名
 * 由部署适配器在部署时归一化写入标准键。无 I/O，无状态。
 */
@Component
public class RconConnectionResolver {

    /** 默认 RCON 端口（ADR-0016 决策 4，统一缺省值） */
    private static final int DEFAULT_RCON_PORT = 27015;

    /**
     * 解析实例的 RCON 端点。
     *
     * @param instance 实例（含 configInfo、portConfig、deployType）
     * @param host     主机（含 ip）；为 null 时返回 empty
     * @return RCON 端点；配置缺失或端口未映射时返回 empty
     */
    public Optional<RconEndpoint> resolve(InstanceVO instance, HostVO host) {
        if (instance == null || host == null || host.getIp() == null || host.getIp().isBlank()) {
            return Optional.empty();
        }

        Map<String, Object> configInfo = instance.getConfigInfo();
        Map<String, Object> portConfig = instance.getPortConfig();

        int port = resolvePort(configInfo, portConfig);
        String password = resolvePassword(configInfo);

        if (password == null || password.isBlank()) {
            return Optional.empty();
        }

        if (!isPortMapped(instance, port)) {
            return Optional.empty();
        }

        RconEndpoint endpoint = new RconEndpoint(host.getIp(), port, password);
        return endpoint.isValid() ? Optional.of(endpoint) : Optional.empty();
    }

    /**
     * 端口解析：configInfo.rconPort → portConfig.rcon（映射记录）→ 默认 27015
     */
    private int resolvePort(Map<String, Object> configInfo, Map<String, Object> portConfig) {
        if (configInfo != null) {
            Object port = configInfo.get("rconPort");
            if (port instanceof Number n) {
                return n.intValue();
            }
        }
        if (portConfig != null) {
            Object port = portConfig.get("rcon");
            if (port instanceof Number n) {
                return n.intValue();
            }
        }
        return DEFAULT_RCON_PORT;
    }

    /**
     * 密码解析：只认标准键 configInfo.rconPassword（ADR-0016 决策 4）
     */
    private String resolvePassword(Map<String, Object> configInfo) {
        if (configInfo == null) return null;
        Object pwd = configInfo.get("rconPassword");
        if (pwd != null && !pwd.toString().isBlank()) return pwd.toString();
        return null;
    }

    /**
     * 判断 RCON 端口是否已映射到宿主机。
     * Native/linuxgsm 直接监听端口，必然可达。
     * Docker 类需检查 portConfig 中是否有映射记录。
     */
    private boolean isPortMapped(InstanceVO instance, int rconPort) {
        // 归一后再判断：native 是 linuxgsm 的历史别名（后端同义），不在此重列字符串。
        // 非 Docker 类（含 native/linuxgsm/空值）直接监听端口，必然可达。
        DeployType type = DeployType.fromCode(instance.getDeployType());
        if (type == null) {
            type = DeployType.LINUX_GSM;
        }
        if (!type.isDockerLike()) {
            return true;
        }
        Map<String, Object> portConfig = instance.getPortConfig();
        if (portConfig == null) return false;
        return portConfig.containsValue(rconPort)
            || portConfig.containsKey("rcon")
            || portConfig.containsKey(String.valueOf(rconPort));
    }
}
