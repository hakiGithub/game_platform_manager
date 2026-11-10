package com.gameplatform.websocket;

import lombok.extern.slf4j.Slf4j;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 握手阶段把 URI 路径拆成具名变量放进 session attributes。
 *
 * <p>改造前六个 handler 各写一份 {@code path.split("/")} 提取器，且各自的
 * 索引假设不同（{@code parts[3]}、{@code parts[4]}、循环找 {@code "containers"}），
 * {@code WebSocketConfig} 注册了路径却一个变量都不提取。
 *
 * <p>本拦截器按注册顺序覆盖全部 6 条端点，产出统一形状：
 * <pre>
 *   /ws/ssh/{hostId}                                  → hostId
 *   /ws/instance/{instanceId}/logs                    → instanceId
 *   /ws/instance/{instanceId}/console                 → instanceId
 *   /ws/docker/{hostId}/containers/{containerId}/exec → hostId, containerId
 *   /ws/docker/{hostId}/containers/{containerId}/logs[/{tail}] → hostId, containerId, tail
 * </pre>
 */
@Slf4j
public class WsHandshakeInterceptor implements HandshakeInterceptor {

    /** session attributes 中存放路径变量的键。 */
    public static final String PATH_VARIABLES = "wsPathVariables";

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                   WebSocketHandler wsHandler, Map<String, Object> attributes) {
        String path = request.getURI().getPath();
        attributes.put(PATH_VARIABLES, parse(path));
        return true;
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                               WebSocketHandler wsHandler, Exception exception) {
        // 无需处理
    }

    /**
     * 解析路径为具名变量。无法识别时返回空 Map（由 handler 报参数缺失）。
     *
     * <p>包级可见以便单测。
     */
    static Map<String, String> parse(String rawPath) {
        Map<String, String> vars = new LinkedHashMap<>();
        if (rawPath == null || rawPath.isEmpty()) {
            return vars;
        }
        String path = rawPath.startsWith("/api") ? rawPath.substring(4) : rawPath;

        // 去掉查询串/首尾斜杠后切分，前导空串丢弃
        String[] parts = path.split("\\?")[0].split("/");
        java.util.List<String> segments = new java.util.ArrayList<>();
        for (String part : parts) {
            if (!part.isEmpty()) {
                segments.add(part);
            }
        }
        // 期望形状：ws / <family> / <id> [/ ...]
        if (segments.size() < 3 || !"ws".equals(segments.get(0))) {
            return vars;
        }

        String family = segments.get(1);
        String id = segments.get(2);
        switch (family) {
            case "ssh" -> vars.put("hostId", id);
            case "instance" -> {
                vars.put("instanceId", id);
                if (segments.size() >= 4) {
                    vars.put("channel", segments.get(3));
                }
            }
            case "docker" -> {
                vars.put("hostId", id);
                // /ws/docker/{hostId}/containers/{containerId}/<channel>[/{tail}]
                for (int i = 3; i < segments.size() - 1; i++) {
                    if ("containers".equals(segments.get(i))) {
                        vars.put("containerId", segments.get(i + 1));
                        if (i + 2 < segments.size()) {
                            vars.put("channel", segments.get(i + 2));
                        }
                        if (i + 3 < segments.size()) {
                            vars.put("tail", segments.get(i + 3));
                        }
                        break;
                    }
                }
            }
            default -> {
                // 未知 family：返回空 Map
            }
        }
        return vars;
    }
}
