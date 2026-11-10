package com.gameplatform.websocket;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gameplatform.deploy.DeploymentAccess;
import com.gameplatform.entity.GameInstance;
import com.gameplatform.entity.Host;
import com.gameplatform.mapper.GameInstanceMapper;
import com.gameplatform.mapper.HostMapper;
import com.gameplatform.plugin.service.ContainerIdResolver;
import lombok.extern.slf4j.Slf4j;
import org.apache.sshd.client.channel.ChannelShell;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketSession;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 实例控制台 handler。
 *
 * <p>本类只剩「按部署方式选传输」这一件真正的职责：
 * docker 类 → {@link DockerExecConnector} 进容器；native → 宿主机 shell 并 cd 到安装目录。
 * 会话生命周期、读取循环、帧协议全在 {@link PtySession} / {@link AbstractWebSocketHandler}。
 */
@Slf4j
@Component
public class InstanceConsoleWebSocketHandler extends AbstractWebSocketHandler {

    private final GameInstanceMapper instanceMapper;
    private final HostMapper hostMapper;
    private final DeploymentAccess deployAccess;
    private final ContainerIdResolver containerIdResolver;
    private final DockerExecConnector dockerExecConnector;

    public InstanceConsoleWebSocketHandler(GameInstanceMapper instanceMapper, HostMapper hostMapper,
                                           DeploymentAccess deployAccess, ConnectionLifecycle lifecycle,
                                           ContainerIdResolver containerIdResolver,
                                           DockerExecConnector dockerExecConnector,
                                           ObjectMapper objectMapper) {
        super(objectMapper, lifecycle);
        this.instanceMapper = instanceMapper;
        this.hostMapper = hostMapper;
        this.deployAccess = deployAccess;
        this.containerIdResolver = containerIdResolver;
        this.dockerExecConnector = dockerExecConnector;
    }

    @Override
    protected String connectionLabel() {
        return "实例控制台";
    }

    @Override
    protected AutoCloseable onOpen(WebSocketSession session, Map<String, String> pathVariables) throws Exception {
        String rawInstanceId = pathVariables.get("instanceId");
        if (rawInstanceId == null || rawInstanceId.isBlank()) {
            throw new IllegalArgumentException("未提供实例ID");
        }
        Long instanceId;
        try {
            instanceId = Long.parseLong(rawInstanceId);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("未提供实例ID");
        }

        GameInstance instance = instanceMapper.selectById(instanceId);
        if (instance == null) {
            throw new IllegalArgumentException("实例不存在");
        }
        Host host = hostMapper.selectById(instance.getHostId());
        if (host == null) {
            throw new IllegalArgumentException("主机不存在");
        }

        AutoCloseable handle = createConnection(instance, host, session);
        send(session, WsFrame.connected("控制台连接成功"));
        send(session, WsFrame.info("实例: " + instance.getInstanceName()));
        log.info("实例控制台连接建立成功: sessionId={}, instanceId={}", session.getId(), instanceId);
        return handle;
    }

    @Override
    protected void onFrame(WebSocketSession session, WsFrame frame) throws Exception {
        if (frame.isPing()) {
            send(session, WsFrame.pong());
            return;
        }
        PtySession pty = ptyOf(session.getId());
        if (pty == null || !pty.isConnected()) {
            send(session, WsFrame.error("控制台连接未建立"));
            return;
        }
        switch (frame.type() == null ? "" : frame.type()) {
            // 控制台历史上有 command（带换行的整条命令）与 input（单次按键）两种方言，
            // 到 PTY 这一层都是写原始字节；命令的换行由前端负责。
            case "command", "input" -> pty.write(dataOf(frame) == null ? "" : dataOf(frame));
            case "resize" -> pty.resize(resizeCols(frame, 80), resizeRows(frame, 24));
            default -> log.warn("未知的消息类型: {}", frame.type());
        }
    }

    private PtySession ptyOf(String sessionId) {
        AutoCloseable handle = connections.get(sessionId);
        return handle instanceof PtySessionHandle h ? h.pty() : null;
    }

    /**
     * 建连（认证统一走 DeploymentAccess）：docker 类 → docker exec 交互终端；native → 宿主机 shell。
     */
    private AutoCloseable createConnection(GameInstance instance, Host host, WebSocketSession session)
            throws Exception {
        DeploymentAccess.SshConnection ssh = deployAccess.connect(host);
        String deployType = instance.getDeployType();

        if (deployAccess.isDockerDeploy(deployType)) {
            // containerId/containerName/projectName 由部署流程写入 runtimeMetadata，
            // configInfo 则是老实例和用户配置的来源。合并顺序与文件管理一致：
            // runtimeMetadata 先铺底，再以 configInfo 覆盖。
            String containerId = containerIdResolver.resolve(
                    toInstanceVO(instance), mergeMetadata(instance));
            DockerExecConnector.OpenedExec opened = dockerExecConnector.openInteractive(host, containerId);
            PtySession pty = new PtySession(opened.channel(), frame -> send(session, frame), lifecycle.executor());
            return new PtySessionHandle(pty, opened.ssh(), "控制台");
        }

        // native：宿主机 shell 并进入安装目录
        ChannelShell channel = ssh.session().createShellChannel();
        channel.setPtyType("xterm-256color");
        channel.open().verify(10000, TimeUnit.MILLISECONDS);

        String installPath = instance.getInstallPath();
        if (installPath != null && !installPath.isEmpty()) {
            channel.getInvertedIn().write(("cd " + installPath + "\n").getBytes(StandardCharsets.UTF_8));
            channel.getInvertedIn().flush();
        }

        PtySession pty = new PtySession(channel, frame -> send(session, frame), lifecycle.executor());
        return new PtySessionHandle(pty, ssh, "控制台");
    }

    /**
     * 合并 configInfo 与 runtimeMetadata 供容器解析。
     *
     * <p>顺序与文件管理一致：runtimeMetadata 先铺底，configInfo 后覆盖。
     * 抽成包级静态方法以便直接单测（避免为了验证合并顺序去 mock 六个协作者）。
     */
    static Map<String, Object> mergeMetadata(GameInstance instance) {
        Map<String, Object> metadata = new HashMap<>();
        if (instance.getRuntimeMetadata() != null) {
            metadata.putAll(instance.getRuntimeMetadata());
        }
        if (instance.getConfigInfo() != null) {
            metadata.putAll(instance.getConfigInfo());
        }
        return metadata;
    }

    private com.gameplatform.vo.InstanceVO toInstanceVO(GameInstance instance) {
        com.gameplatform.vo.InstanceVO vo = new com.gameplatform.vo.InstanceVO();
        vo.setId(instance.getId());
        vo.setHostId(instance.getHostId());
        vo.setDeployType(instance.getDeployType());
        vo.setConfigInfo(instance.getConfigInfo());
        vo.setInstallPath(instance.getInstallPath());
        vo.setGameCode(instance.getGameCode());
        return vo;
    }

}
