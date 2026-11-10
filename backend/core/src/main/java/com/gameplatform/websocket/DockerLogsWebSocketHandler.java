package com.gameplatform.websocket;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gameplatform.deploy.DeploymentAccess;
import com.gameplatform.entity.Host;
import com.gameplatform.mapper.HostMapper;
import lombok.extern.slf4j.Slf4j;
import org.apache.sshd.client.channel.ChannelExec;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketSession;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Docker 容器实时日志流 handler。
 *
 * <p>传输是 {@code docker logs -f}（行式 exec 通道），与 PTY 的字节流不同，
 * 因此自带一个行读取循环；但**帧协议、发送串行化、注册/注销**仍走
 * {@link AbstractWebSocketHandler}，不再自建 {@code WsMessage}/{@code sendMessage}。
 *
 * <p>顺带修掉一处静默丢数据：改造前后端把 {@code --timestamps} 的时间戳剥进一个
 * {@code timestamp} 字段，而前端只读 {@code data}、时间戳靠正则从行文本里再解析——
 * 于是时间戳在链路上被丢掉了。现在整行原样下发，前端按既有正则解析即可。
 */
@Slf4j
@Component
public class DockerLogsWebSocketHandler extends AbstractWebSocketHandler {

    private final HostMapper hostMapper;
    private final DeploymentAccess deployAccess;

    public DockerLogsWebSocketHandler(HostMapper hostMapper, DeploymentAccess deployAccess,
                                      ConnectionLifecycle lifecycle, ObjectMapper objectMapper) {
        super(objectMapper, lifecycle);
        this.hostMapper = hostMapper;
        this.deployAccess = deployAccess;
    }

    @Override
    protected String connectionLabel() {
        return "Docker Logs";
    }

    @Override
    protected AutoCloseable onOpen(WebSocketSession session, Map<String, String> pathVariables) throws Exception {
        Long hostId = parseLong(pathVariables.get("hostId"));
        String containerId = pathVariables.get("containerId");
        if (hostId == null || containerId == null || containerId.isBlank()) {
            throw new IllegalArgumentException("缺少必要参数");
        }

        Host host = hostMapper.selectById(hostId);
        if (host == null) {
            throw new IllegalArgumentException("主机不存在");
        }

        Integer tail = parseTail(pathVariables.get("tail"));
        DockerLogsSession logsSession = createLogsSession(host, containerId, tail, session);
        send(session, WsFrame.connected("Docker Logs 连接成功"));
        log.info("Docker Logs 连接建立成功: sessionId={}, container={}", session.getId(), containerId);
        return logsSession;
    }

    private DockerLogsSession createLogsSession(Host host, String containerId, Integer tail,
                                                WebSocketSession webSocketSession) throws Exception {
        DeploymentAccess.SshConnection ssh = deployAccess.connect(host);

        StringBuilder logsCommand = new StringBuilder("docker logs -f");
        logsCommand.append(" --tail ").append(tail != null && tail > 0 ? tail : 100);
        logsCommand.append(" --timestamps");
        logsCommand.append(" ").append(containerId);

        ChannelExec channel = ssh.session().createExecChannel(logsCommand.toString());
        channel.open().verify(10000, TimeUnit.MILLISECONDS);

        return new DockerLogsSession(ssh, channel, webSocketSession);
    }

    private static Integer parseTail(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Long parseLong(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * 行式日志会话：{@code docker logs -f} 输出是一行一条，按行读比字节轮询更贴合。
     */
    private class DockerLogsSession implements AutoCloseable {
        private final DeploymentAccess.SshConnection ssh;
        private final ChannelExec channel;
        private final WebSocketSession webSocketSession;
        private final AtomicBoolean connected = new AtomicBoolean(true);
        private Future<?> outputReader;

        DockerLogsSession(DeploymentAccess.SshConnection ssh, ChannelExec channel,
                          WebSocketSession webSocketSession) {
            this.ssh = ssh;
            this.channel = channel;
            this.webSocketSession = webSocketSession;
            startOutputReader();
        }

        private void startOutputReader() {
            outputReader = lifecycle.executor().submit(() -> {
                try (BufferedReader stdout = new BufferedReader(
                             new InputStreamReader(channel.getInvertedOut(), StandardCharsets.UTF_8));
                     BufferedReader stderr = new BufferedReader(
                             new InputStreamReader(channel.getInvertedErr(), StandardCharsets.UTF_8))) {

                    String line;
                    while (connected.get() && (line = stdout.readLine()) != null) {
                        send(webSocketSession, WsFrame.of("log", line));
                    }
                    while (connected.get() && (line = stderr.readLine()) != null) {
                        send(webSocketSession, WsFrame.of("log", line));
                    }
                } catch (Exception e) {
                    if (connected.get()) {
                        log.error("读取日志失败: {}", e.getMessage());
                        send(webSocketSession, WsFrame.of("log", "日志流结束: " + e.getMessage()));
                    }
                }
            });
        }

        @Override
        public void close() {
            if (!connected.compareAndSet(true, false)) {
                return;
            }
            if (outputReader != null) {
                outputReader.cancel(true);
            }
            try {
                channel.close();
            } catch (Exception e) {
                log.debug("关闭日志通道失败: {}", e.getMessage());
            }
            ssh.close();
            log.info("Docker Logs 会话已关闭");
        }
    }
}
