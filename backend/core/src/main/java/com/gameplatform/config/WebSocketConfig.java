package com.gameplatform.config;

import com.gameplatform.websocket.DockerExecWebSocketHandler;
import com.gameplatform.websocket.DockerLogsWebSocketHandler;
import com.gameplatform.websocket.InstanceConsoleWebSocketHandler;
import com.gameplatform.websocket.InstanceLogWebSocketHandler;
import com.gameplatform.websocket.SshWebSocketHandler;
import com.gameplatform.websocket.WsHandshakeInterceptor;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * WebSocket 端点注册。
 *
 * <p>路径变量由 {@link WsHandshakeInterceptor} 在握手阶段拆好放进 session attributes，
 * handler 不再各自 {@code path.split("/")} 并猜索引。
 */
@Configuration
@EnableWebSocket
@RequiredArgsConstructor
public class WebSocketConfig implements WebSocketConfigurer {

    private final SshWebSocketHandler sshWebSocketHandler;
    private final InstanceLogWebSocketHandler instanceLogWebSocketHandler;
    private final InstanceConsoleWebSocketHandler instanceConsoleWebSocketHandler;
    private final DockerExecWebSocketHandler dockerExecWebSocketHandler;
    private final DockerLogsWebSocketHandler dockerLogsWebSocketHandler;

    @Bean
    public WsHandshakeInterceptor wsHandshakeInterceptor() {
        return new WsHandshakeInterceptor();
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        WsHandshakeInterceptor interceptor = wsHandshakeInterceptor();

        registry.addHandler(sshWebSocketHandler, "/ws/ssh/*")
                .addInterceptors(interceptor)
                .setAllowedOriginPatterns("*");

        registry.addHandler(instanceLogWebSocketHandler, "/ws/instance/*/logs")
                .addInterceptors(interceptor)
                .setAllowedOriginPatterns("*");

        registry.addHandler(instanceConsoleWebSocketHandler, "/ws/instance/*/console")
                .addInterceptors(interceptor)
                .setAllowedOriginPatterns("*");

        registry.addHandler(dockerExecWebSocketHandler, "/ws/docker/*/containers/*/exec")
                .addInterceptors(interceptor)
                .setAllowedOriginPatterns("*");

        // Docker 实时日志：可选尾部 /{tail}
        registry.addHandler(dockerLogsWebSocketHandler,
                        "/ws/docker/*/containers/*/logs", "/ws/docker/*/containers/*/logs/*")
                .addInterceptors(interceptor)
                .setAllowedOriginPatterns("*");
    }
}
