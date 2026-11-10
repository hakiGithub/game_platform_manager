package com.gameplatform.websocket;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 六个 WebSocket handler 的公共骨架。
 *
 * <p>改造前每个 handler 各写一遍这些东西（grep 实测：{@code WsMessage} 内部类 6 份、
 * {@code sendMessage} 6 份、{@code sendErrorMessage} 6 份、{@code handleTransportError}
 * 覆写 6 份、{@code new ObjectMapper()} 15 处、手写 {@code path.split("/")} 6 份）。
 *
 * <p>本类收归四件事，子类只回答「连上来之后做什么」：
 * <ol>
 *   <li>帧序列化与发送（唯一出口，经 {@link #send}）</li>
 *   <li>入站文本 → {@link WsFrame} 的解析（含裸文本 {@code "ping"} 的兼容）</li>
 *   <li>会话注册表 + {@link ConnectionLifecycle} 的注销顺序</li>
 *   <li>传输错误的统一处理（正常断开不刷 ERROR 日志）</li>
 * </ol>
 *
 * <p>路由参数由 {@code WebSocketConfig} 的 {@link WsHandshakeInterceptor} 提前拆好放进
 * session attributes，子类不再自己 {@code parts[3]}。
 */
@Slf4j
public abstract class AbstractWebSocketHandler extends TextWebSocketHandler {

    protected final ObjectMapper objectMapper;
    protected final ConnectionLifecycle lifecycle;

    /** wsSessionId → 可关闭资源（PTY 会话 / 日志读取任务等） */
    protected final ConcurrentHashMap<String, AutoCloseable> connections = new ConcurrentHashMap<>();

    protected AbstractWebSocketHandler(ObjectMapper objectMapper, ConnectionLifecycle lifecycle) {
        this.objectMapper = objectMapper;
        this.lifecycle = lifecycle;
    }

    // ==================== 子类钩子 ====================

    /**
     * 连接建立后的初始化；返回值注册进 {@link ConnectionLifecycle}，
     * 关闭时由框架调用其 {@code close()}。返回 null 表示无需注册。
     */
    protected abstract AutoCloseable onOpen(WebSocketSession session, Map<String, String> pathVariables)
            throws Exception;

    /**
     * 处理一帧入站消息。默认只响心跳。
     *
     * @param session 前端会话
     * @param frame   解析后的帧
     */
    protected void onFrame(WebSocketSession session, WsFrame frame) throws Exception {
        if (frame.isPing()) {
            send(session, WsFrame.pong());
        }
    }

    /** 子类日志用的连接类型名（如 "Docker Exec"）。 */
    protected abstract String connectionLabel();

    // ==================== 模板方法 ====================

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        Map<String, String> pathVariables = pathVariablesOf(session);
        try {
            AutoCloseable resource = onOpen(session, pathVariables);
            if (resource != null) {
                connections.put(session.getId(), resource);
                lifecycle.register(session.getId(), resource);
            }
        } catch (IllegalArgumentException e) {
            // 参数/资源类失败：属于可预期的用户错误，回一帧 error 再关
            send(session, WsFrame.error(e.getMessage()));
            session.close();
        } catch (Exception e) {
            log.error("{} 连接建立失败: {}", connectionLabel(), e.getMessage(), e);
            send(session, WsFrame.error(connectionLabel() + "连接失败: " + e.getMessage()));
            session.close();
        }
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
        try {
            WsFrame frame = parseFrame(message.getPayload());
            if (frame == null) {
                return;
            }
            onFrame(session, frame);
        } catch (Exception e) {
            log.error("{} 处理消息失败: {}", connectionLabel(), e.getMessage(), e);
            send(session, WsFrame.error("处理消息失败: " + e.getMessage()));
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) throws Exception {
        log.info("{} 连接关闭: {}, status={}", connectionLabel(), session.getId(), status);
        connections.remove(session.getId());
        lifecycle.unregister(session.getId());
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) throws Exception {
        if (isNormalDisconnect(exception)) {
            log.debug("{} 连接已结束: {}, reason={}", connectionLabel(), session.getId(), exception.getMessage());
        } else {
            log.warn("{} 传输异常: {}, reason={}", connectionLabel(), session.getId(), exception.getMessage());
        }
        connections.remove(session.getId());
        lifecycle.unregister(session.getId());
    }

    // ==================== 帧解析（唯一） ====================

    /**
     * 文本 → 帧。裸文本 {@code "ping"} 归一为心跳帧（两种方言在此收口）。
     *
     * @return 解析结果；无法解析时返回 null（不抛异常，避免脏帧打断连接）
     */
    @SuppressWarnings("unchecked")
    protected WsFrame parseFrame(String payload) {
        if (payload == null || payload.isEmpty()) {
            return null;
        }
        if (WsFrame.PING_TYPE.equals(payload.trim())) {
            return WsFrame.of(WsFrame.PING_TYPE, null);
        }
        try {
            Map<String, Object> map = objectMapper.readValue(payload, Map.class);
            return new WsFrame(
                    stringOf(map, "type"),
                    stringOf(map, "data"),
                    intOf(map, "cols"),
                    intOf(map, "rows"));
        } catch (Exception e) {
            log.debug("无法解析为 JSON 帧，按纯文本输出处理: {}", e.getMessage());
            return WsFrame.output(payload);
        }
    }

    /** 取帧里 {@code data} 字段（命令、输入、行数、暂停标志都用它）。 */
    protected static String dataOf(WsFrame frame) {
        return frame.data();
    }

    /**
     * PTY 尺寸的**唯一**解析：容忍 Number 与数字字符串，缺失/非法用默认值。
     *
     * <p>改造前有三套互不兼容的解析：容错的 {@code readDimension}、
     * 会因字符串 NPE 的 {@code (Number)} 强转、Ssh 的「先读顶层、否则再解析 data 里的 JSON」。
     */
    protected static int resizeCols(WsFrame frame, int defaultCols) {
        return frame.cols() != null && frame.cols() > 0 ? frame.cols() : defaultCols;
    }

    protected static int resizeRows(WsFrame frame, int defaultRows) {
        return frame.rows() != null && frame.rows() > 0 ? frame.rows() : defaultRows;
    }

    // ==================== 发送（唯一出口） ====================

    /** 发送一帧。所有出站消息都必须经过这里，串行化在此完成。 */
    protected void send(WebSocketSession session, WsFrame frame) {
        if (frame == null) {
            return;
        }
        try {
            String json = objectMapper.writeValueAsString(frame);
            // 输出线程与消息处理线程会并发写同一 session
            synchronized (session) {
                if (session.isOpen()) {
                    session.sendMessage(new TextMessage(json));
                }
            }
        } catch (Exception e) {
            log.error("发送帧失败: type={}, reason={}", frame.type(), e.getMessage());
        }
    }

    // ==================== 工具 ====================

    /** 由 handshake interceptor 写入的路径变量。 */
    @SuppressWarnings("unchecked")
    protected Map<String, String> pathVariablesOf(WebSocketSession session) {
        Object attributes = session.getAttributes().get(WsHandshakeInterceptor.PATH_VARIABLES);
        if (attributes instanceof Map<?, ?> map) {
            return (Map<String, String>) map;
        }
        return Map.of();
    }

    private static boolean isNormalDisconnect(Throwable throwable) {
        if (throwable == null) {
            return false;
        }
        if (throwable instanceof java.io.EOFException
                || throwable instanceof java.nio.channels.ClosedChannelException) {
            return true;
        }
        String message = throwable.getMessage();
        return message != null && message.toLowerCase().contains("connection reset");
    }

    private static String stringOf(Map<String, Object> map, String key) {
        Object v = map.get(key);
        return v == null ? null : String.valueOf(v);
    }

    private static Integer intOf(Map<String, Object> map, String key) {
        Object v = map.get(key);
        if (v instanceof Number n) {
            return n.intValue();
        }
        if (v instanceof String s && !s.isBlank()) {
            try {
                return Integer.parseInt(s.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }
}
