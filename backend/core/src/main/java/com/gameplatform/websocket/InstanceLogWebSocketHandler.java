package com.gameplatform.websocket;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketSession;

import java.util.Map;
import java.util.concurrent.Future;

/**
 * 实例日志流 handler。
 *
 * <p>本类只剩「起一个日志读取任务」；帧协议、发送串行化、会话注册与注销
 * 全部在 {@link AbstractWebSocketHandler} 里。
 */
@Slf4j
@Component
public class InstanceLogWebSocketHandler extends AbstractWebSocketHandler {

    private final DeployAdapterLogProvider logProvider;

    public InstanceLogWebSocketHandler(ConnectionLifecycle lifecycle,
                                       DeployAdapterLogProvider logProvider,
                                       ObjectMapper objectMapper) {
        super(objectMapper, lifecycle);
        this.logProvider = logProvider;
    }

    @Override
    protected String connectionLabel() {
        return "实例日志";
    }

    @Override
    protected AutoCloseable onOpen(WebSocketSession session, Map<String, String> pathVariables) throws Exception {
        Long instanceId = parseInstanceId(pathVariables.get("instanceId"));
        LogReaderTask readerTask = new LogReaderTask(instanceId, session);
        Future<?> future = lifecycle.executor().submit(readerTask);
        readerTask.setFuture(future);

        send(session, WsFrame.connected("日志连接成功"));
        log.info("实例日志读取启动: sessionId={}, instanceId={}", session.getId(), instanceId);
        return readerTask;
    }

    @Override
    protected void onFrame(WebSocketSession session, WsFrame frame) throws Exception {
        if (frame.isPing()) {
            send(session, WsFrame.pong());
            return;
        }
        AutoCloseable handle = connections.get(session.getId());
        if (!(handle instanceof LogReaderTask readerTask)) {
            send(session, WsFrame.error("日志读取未启动"));
            return;
        }
        switch (frame.type() == null ? "" : frame.type()) {
            case "lines" -> {
                String data = dataOf(frame);
                if (data != null) {
                    try {
                        readerTask.setLines(Integer.parseInt(data.trim()));
                    } catch (NumberFormatException e) {
                        log.warn("非法的行数参数: {}", data);
                    }
                }
            }
            case "pause" -> {
                boolean paused = Boolean.parseBoolean(dataOf(frame));
                readerTask.setPaused(paused);
                send(session, WsFrame.status(paused ? "paused" : "resumed"));
            }
            default -> log.warn("未知的消息类型: {}", frame.type());
        }
    }

    private Long parseInstanceId(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("未提供实例ID");
        }
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("未提供实例ID");
        }
    }

    /**
     * 日志读取任务：轮询 + 增量 diff 语义由 {@link LogTailer} 承载，
     * 本类只负责调度与把内容作为帧发出。
     */
    private class LogReaderTask implements Runnable, AutoCloseable {
        private final Long instanceId;
        private final WebSocketSession session;
        private final LogTailer tailer;

        private volatile boolean paused = false;
        private volatile boolean running = true;
        private Future<?> future;

        LogReaderTask(Long instanceId, WebSocketSession session) {
            this.instanceId = instanceId;
            this.session = session;
            this.tailer = new LogTailer(logProvider, instanceId, 100);
        }

        void setFuture(Future<?> future) {
            this.future = future;
        }

        void setLines(int lines) {
            tailer.setLines(lines);
        }

        void setPaused(boolean paused) {
            this.paused = paused;
        }

        @Override
        public void run() {
            log.info("开始读取实例日志: instanceId={}", instanceId);
            while (running && session.isOpen()) {
                try {
                    if (!paused) {
                        String newContent = tailer.pollOnce();
                        if (newContent != null && !newContent.isEmpty()) {
                            send(session, WsFrame.of("log", newContent));
                        }
                    }
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Exception e) {
                    log.error("读取日志失败: {}", e.getMessage());
                    send(session, WsFrame.error("读取日志失败: " + e.getMessage()));
                    break;
                }
            }
            log.info("实例日志读取结束: instanceId={}", instanceId);
        }

        @Override
        public void close() {
            running = false;
            if (future != null) {
                future.cancel(true);
            }
        }
    }
}
