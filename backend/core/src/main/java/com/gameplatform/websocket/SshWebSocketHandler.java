package com.gameplatform.websocket;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gameplatform.deploy.DeploymentAccess;
import com.gameplatform.entity.Host;
import com.gameplatform.mapper.HostMapper;
import lombok.extern.slf4j.Slf4j;
import org.apache.sshd.client.channel.ChannelShell;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketSession;

import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Web SSH 终端 handler。
 *
 * <p>本类只剩「路由 + 鉴权 + 选数据源」：会话生命周期、读取循环、帧协议、
 * 串行化写出全部在 {@link PtySession} 与 {@link AbstractWebSocketHandler} 里。
 */
@Slf4j
@Component
public class SshWebSocketHandler extends AbstractWebSocketHandler {

    private final HostMapper hostMapper;
    private final DeploymentAccess deployAccess;

    public SshWebSocketHandler(HostMapper hostMapper, DeploymentAccess deployAccess,
                               ConnectionLifecycle lifecycle, ObjectMapper objectMapper) {
        super(objectMapper, lifecycle);
        this.hostMapper = hostMapper;
        this.deployAccess = deployAccess;
    }

    @Override
    protected String connectionLabel() {
        return "SSH";
    }

    @Override
    protected AutoCloseable onOpen(WebSocketSession session, Map<String, String> pathVariables) throws Exception {
        Long hostId = parseLong(pathVariables.get("hostId"), "未提供主机ID");
        Host host = hostMapper.selectById(hostId);
        if (host == null) {
            throw new IllegalArgumentException("主机不存在");
        }

        DeploymentAccess.SshConnection ssh = deployAccess.connect(host);
        ChannelShell channel = ssh.session().createShellChannel();
        channel.setPtyType("xterm-256color");
        channel.open().verify(10000, TimeUnit.MILLISECONDS);

        PtySession pty = new PtySession(channel, frame -> send(session, frame), lifecycle.executor());
        send(session, WsFrame.connected("SSH连接成功"));
        log.info("SSH连接建立成功: sessionId={}, host={}", session.getId(), host.getHostName());

        // PTY 关闭时一并释放 SSH 连接（顺序由 PtySessionHandle 保证）
        return new PtySessionHandle(pty, ssh, "SSH");
    }

    @Override
    protected void onFrame(WebSocketSession session, WsFrame frame) throws Exception {
        if (frame.isPing()) {
            send(session, WsFrame.pong());
            return;
        }
        PtySession pty = ptyOf(session.getId());
        if (pty == null || !pty.isConnected()) {
            send(session, WsFrame.error("SSH连接未建立"));
            return;
        }
        switch (frame.type() == null ? "" : frame.type()) {
            case "command", "input" -> pty.write(dataOf(frame) == null ? "" : dataOf(frame));
            case "resize" -> pty.resize(resizeCols(frame, 80), resizeRows(frame, 24));
            default -> log.warn("未知的消息类型: {}", frame.type());
        }
    }

    private PtySession ptyOf(String sessionId) {
        AutoCloseable handle = connections.get(sessionId);
        return handle instanceof PtySessionHandle h ? h.pty() : null;
    }

    private Long parseLong(String raw, String missingMessage) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException(missingMessage);
        }
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(missingMessage);
        }
    }

}
