package com.gameplatform.websocket;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 路径变量解析（替代六个 handler 各自的 {@code path.split("/")}）。
 */
class WsHandshakeInterceptorTest {

    @Test
    @DisplayName("SSH 端点：/ws/ssh/{hostId}")
    void parseSsh() {
        assertThat(WsHandshakeInterceptor.parse("/ws/ssh/42"))
                .containsEntry("hostId", "42");
    }

    @Test
    @DisplayName("实例端点：console 与 logs 都拿到 instanceId 与 channel")
    void parseInstance() {
        Map<String, String> console = WsHandshakeInterceptor.parse("/ws/instance/107/console");
        assertThat(console).containsEntry("instanceId", "107").containsEntry("channel", "console");

        Map<String, String> logs = WsHandshakeInterceptor.parse("/ws/instance/107/logs");
        assertThat(logs).containsEntry("instanceId", "107").containsEntry("channel", "logs");
    }

    @Test
    @DisplayName("Docker exec：hostId + containerId + channel")
    void parseDockerExec() {
        Map<String, String> vars = WsHandshakeInterceptor.parse("/ws/docker/10/containers/abc123def456/exec");
        assertThat(vars)
                .containsEntry("hostId", "10")
                .containsEntry("containerId", "abc123def456")
                .containsEntry("channel", "exec");
    }

    @Test
    @DisplayName("Docker logs：可选的 tail 段")
    void parseDockerLogsWithTail() {
        Map<String, String> plain = WsHandshakeInterceptor.parse("/ws/docker/10/containers/abc/logs");
        assertThat(plain)
                .containsEntry("hostId", "10")
                .containsEntry("containerId", "abc")
                .containsEntry("channel", "logs");
        assertThat(plain).doesNotContainKey("tail");

        Map<String, String> withTail = WsHandshakeInterceptor.parse("/ws/docker/10/containers/abc/logs/250");
        assertThat(withTail).containsEntry("tail", "250");
    }

    @Test
    @DisplayName("/api 前缀与查询串都不影响解析")
    void parseIgnoresApiPrefixAndQueryString() {
        assertThat(WsHandshakeInterceptor.parse("/api/ws/ssh/7"))
                .containsEntry("hostId", "7");
        assertThat(WsHandshakeInterceptor.parse("/ws/ssh/7?token=xyz&cols=120"))
                .containsEntry("hostId", "7");
    }

    @Test
    @DisplayName("无法识别的路径返回空 Map（由 handler 报参数缺失）")
    void parseUnknownReturnsEmpty() {
        assertThat(WsHandshakeInterceptor.parse(null)).isEmpty();
        assertThat(WsHandshakeInterceptor.parse("")).isEmpty();
        assertThat(WsHandshakeInterceptor.parse("/ws")).isEmpty();
        assertThat(WsHandshakeInterceptor.parse("/ws/unknown/1")).isEmpty();
        assertThat(WsHandshakeInterceptor.parse("/other/ssh/1")).isEmpty();
    }
}
