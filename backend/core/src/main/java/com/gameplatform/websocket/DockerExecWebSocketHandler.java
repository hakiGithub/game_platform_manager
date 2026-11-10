package com.gameplatform.websocket;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gameplatform.entity.Host;
import com.gameplatform.mapper.HostMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketSession;

import java.util.Map;

/**
 * Docker exec 终端 handler（容器详情页的「终端」Tab）。
 *
 * <p>改造前本类不接受 {@code {type:"input"}}——前端 {@code DockerTerminal.vue} 发的正是
 * {@code input}，于是每次按键都落进 {@code log.warn("未知的消息类型")} 被静默丢弃。
 * 现在统一由 {@link #onFrame} 同时接受 {@code command} 与 {@code input}。
 */
@Slf4j
@Component
public class DockerExecWebSocketHandler extends AbstractWebSocketHandler {

    private final HostMapper hostMapper;
    private final DockerExecConnector dockerExecConnector;

    public DockerExecWebSocketHandler(HostMapper hostMapper, DockerExecConnector dockerExecConnector,
                                      ConnectionLifecycle lifecycle, ObjectMapper objectMapper) {
        super(objectMapper, lifecycle);
        this.hostMapper = hostMapper;
        this.dockerExecConnector = dockerExecConnector;
    }

    @Override
    protected String connectionLabel() {
        return "Docker Exec";
    }

    @Override
    protected AutoCloseable onOpen(WebSocketSession session, Map<String, String> pathVariables) throws Exception {
        Long hostId = parseLong(pathVariables.get("hostId"), "缺少必要参数");
        String containerId = pathVariables.get("containerId");
        if (containerId == null || containerId.isBlank()) {
            throw new IllegalArgumentException("缺少必要参数");
        }

        Host host = hostMapper.selectById(hostId);
        if (host == null) {
            throw new IllegalArgumentException("主机不存在");
        }

        DockerExecConnector.OpenedExec opened = dockerExecConnector.openInteractive(host, containerId);
        PtySession pty = new PtySession(opened.channel(), frame -> send(session, frame), lifecycle.executor());
        send(session, WsFrame.connected("Docker Exec 连接成功"));
        log.info("Docker Exec 连接建立成功: sessionId={}, container={}", session.getId(), containerId);

        return new PtySessionHandle(pty, opened.ssh(), "Docker Exec");
    }

    @Override
    protected void onFrame(WebSocketSession session, WsFrame frame) throws Exception {
        if (frame.isPing()) {
            send(session, WsFrame.pong());
            return;
        }
        PtySession pty = ptyOf(session.getId());
        if (pty == null || !pty.isConnected()) {
            send(session, WsFrame.error("连接未建立"));
            return;
        }
        switch (frame.type() == null ? "" : frame.type()) {
            // command 与 input 等价：都是往 PTY 写原始字节。
            // 前端 DockerTerminal.vue 发 input，实例控制台发 command —— 两种都收。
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
