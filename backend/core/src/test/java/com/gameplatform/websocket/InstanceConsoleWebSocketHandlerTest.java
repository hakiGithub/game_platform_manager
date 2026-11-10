package com.gameplatform.websocket;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gameplatform.entity.GameInstance;
import org.apache.sshd.client.channel.PtyCapableChannelSession;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.WebSocketSession;

import java.io.ByteArrayInputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 控制台/PTY 子系统的回归测试。
 *
 * <p>改造前这组断言需要 10 个 {@code @Mock}（含 WebSocketSession、ChannelShell、
 * ClientSession、DeploymentAccess、三个 Mapper 等），因为合并、分帧、resize 都埋在
 * handler 的大方法体里。抽出 {@link PtySession} 与 {@code mergeMetadata} 之后，
 * 只需要 2 个 mock（{@code PtyCapableChannelSession} + {@code WebSocketSession}）
 * 就能直接断言「resize 落到 sendWindowChange」这条承重行为。
 */
class InstanceConsoleWebSocketHandlerTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    // ==================== 元数据合并（顺序是承重规则） ====================

    @Test
    @DisplayName("configInfo 覆盖 runtimeMetadata（与文件管理同一顺序）")
    void mergeMetadata_configInfoOverridesRuntimeMetadata() {
        GameInstance instance = new GameInstance();
        instance.setRuntimeMetadata(Map.of("containerName", "from-runtime", "containerId", "abc123"));
        Map<String, Object> configInfo = new HashMap<>();
        configInfo.put("containerName", "from-config");
        configInfo.put("CONTAINER_NAME", "dnf_tw");
        instance.setConfigInfo(configInfo);

        Map<String, Object> merged = InstanceConsoleWebSocketHandler.mergeMetadata(instance);

        assertThat(merged).containsEntry("containerName", "from-config");
        // runtimeMetadata 独有键保留：compose 实例靠它拿容器标识
        assertThat(merged).containsEntry("containerId", "abc123");
        assertThat(merged).containsEntry("CONTAINER_NAME", "dnf_tw");
    }

    @Test
    @DisplayName("缺失的元数据不会导致 NPE")
    void mergeMetadata_handlesNulls() {
        GameInstance instance = new GameInstance();
        assertThat(InstanceConsoleWebSocketHandler.mergeMetadata(instance)).isEmpty();

        instance.setRuntimeMetadata(Map.of("containerId", "abc"));
        assertThat(InstanceConsoleWebSocketHandler.mergeMetadata(instance))
                .containsEntry("containerId", "abc");

        instance.setRuntimeMetadata(null);
        instance.setConfigInfo(Map.of("containerName", "x"));
        assertThat(InstanceConsoleWebSocketHandler.mergeMetadata(instance))
                .containsEntry("containerName", "x");
    }

    // ==================== 帧解析（唯一一套） ====================

    private WsFrame parse(String payload) {
        AbstractWebSocketHandler probe = new AbstractWebSocketHandler(objectMapper, null) {
            @Override
            protected AutoCloseable onOpen(WebSocketSession session, Map<String, String> pathVariables) {
                return null;
            }

            @Override
            protected String connectionLabel() {
                return "probe";
            }
        };
        return probe.parseFrame(payload);
    }

    @Test
    @DisplayName("裸文本 ping 与 JSON ping 归一为同一种心跳帧")
    void parseFrame_normalisesBothPingDialects() {
        assertThat(parse("ping").isPing()).isTrue();
        assertThat(parse("{\"type\":\"ping\"}").isPing()).isTrue();
        assertThat(parse("{\"type\":\"ping\",\"data\":\"\"}").isPing()).isTrue();
    }

    @Test
    @DisplayName("resize 的 cols/rows 容忍数字与数字字符串")
    void parseFrame_resizeDimensionsTolerateStringAndNumber() {
        WsFrame numeric = parse("{\"type\":\"resize\",\"cols\":125,\"rows\":22}");
        assertThat(numeric.cols()).isEqualTo(125);
        assertThat(numeric.rows()).isEqualTo(22);

        // 改造前 SSH 路径会因 (Number) 强转在字符串上抛 ClassCastException
        WsFrame textual = parse("{\"type\":\"resize\",\"cols\":\"132\",\"rows\":\"43\"}");
        assertThat(textual.cols()).isEqualTo(132);
        assertThat(textual.rows()).isEqualTo(43);

        WsFrame invalid = parse("{\"type\":\"resize\",\"cols\":\"abc\"}");
        assertThat(invalid.cols()).isNull();
    }

    @Test
    @DisplayName("非 JSON 载荷按纯文本输出处理，不打断连接")
    void parseFrame_nonJsonBecomesOutputFrame() {
        WsFrame frame = parse("ls -la\n");
        assertThat(frame.type()).isEqualTo("output");
        assertThat(frame.data()).isEqualTo("ls -la\n");
    }

    @Test
    @DisplayName("input 与 command 都携带 data，两条方言统一落到 PTY 写入")
    void parseFrame_inputAndCommandBothCarryData() {
        assertThat(parse("{\"type\":\"input\",\"data\":\"a\"}").data()).isEqualTo("a");
        // 命令里的换行必须是 JSON 转义（\\n），否则是非法 JSON 会走纯文本兜底
        assertThat(parse("{\"type\":\"command\",\"data\":\"ls\\n\"}").data()).isEqualTo("ls\n");
    }

    // ==================== resize 真正落到 sendWindowChange ====================

    @Test
    @DisplayName("resize 真正下发到 PTY（不再是空实现）")
    void ptyResize_actuallySendsWindowChange() throws Exception {
        PtyCapableChannelSession channel = mock(PtyCapableChannelSession.class);
        WebSocketSession session = mock(WebSocketSession.class);
        when(channel.getInvertedOut()).thenReturn(new ByteArrayInputStream(new byte[0]));
        when(channel.getInvertedErr()).thenReturn(new ByteArrayInputStream(new byte[0]));
        when(channel.isOpen()).thenReturn(true);
        when(session.isOpen()).thenReturn(true);

        ExecutorService executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        try (PtySession pty = new PtySession(channel, frame -> { }, executor)) {
            assertThat(pty.resize(125, 22)).isTrue();
            verify(channel).sendWindowChange(125, 22);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    @DisplayName("非法尺寸不下发（避免把 0 传给远端导致 PTY 异常）")
    void ptyResize_rejectsInvalidDimensions() throws Exception {
        PtyCapableChannelSession channel = mock(PtyCapableChannelSession.class);
        WebSocketSession session = mock(WebSocketSession.class);
        when(channel.getInvertedOut()).thenReturn(new ByteArrayInputStream(new byte[0]));
        when(channel.getInvertedErr()).thenReturn(new ByteArrayInputStream(new byte[0]));
        when(channel.isOpen()).thenReturn(true);
        when(session.isOpen()).thenReturn(true);

        ExecutorService executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        try (PtySession pty = new PtySession(channel, frame -> { }, executor)) {
            assertThat(pty.resize(0, 24)).isFalse();
            assertThat(pty.resize(80, -1)).isFalse();
            verify(channel, org.mockito.Mockito.never()).sendWindowChange(
                    org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyInt());
        } finally {
            executor.shutdownNow();
        }
    }
}
