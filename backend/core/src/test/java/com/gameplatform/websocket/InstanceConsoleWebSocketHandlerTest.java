package com.gameplatform.websocket;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gameplatform.deploy.DeploymentAccess;
import com.gameplatform.entity.GameInstance;
import com.gameplatform.entity.Host;
import com.gameplatform.mapper.GameInstanceMapper;
import com.gameplatform.mapper.HostMapper;
import com.gameplatform.plugin.service.ContainerIdResolver;
import com.gameplatform.vo.InstanceVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.apache.sshd.client.channel.ChannelShell;
import org.apache.sshd.client.session.ClientSession;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.ByteArrayOutputStream;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link InstanceConsoleWebSocketHandler} 控制台建连回归测试。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class InstanceConsoleWebSocketHandlerTest {

    @Mock private GameInstanceMapper instanceMapper;
    @Mock private HostMapper hostMapper;
    @Mock private DeploymentAccess deployAccess;
    @Mock private ConnectionLifecycle lifecycle;
    @Mock private ContainerIdResolver containerIdResolver;
    @Mock private DockerExecConnector dockerExecConnector;
    @Mock private WebSocketSession session;
    @Mock private DeploymentAccess.SshConnection sshConnection;
    @Mock private ChannelShell execChannel;

    private InstanceConsoleWebSocketHandler handler;

    @BeforeEach
    void setUp() throws Exception {
        handler = new InstanceConsoleWebSocketHandler(instanceMapper, hostMapper, deployAccess,
                lifecycle, containerIdResolver, dockerExecConnector);
        when(session.getId()).thenReturn("ws-test");
        when(session.getUri()).thenReturn(URI.create("/ws/instance/107/console"));
        when(session.isOpen()).thenReturn(true);
        when(deployAccess.isDockerDeploy("docker-compose")).thenReturn(true);
        when(containerIdResolver.resolve(any(InstanceVO.class), anyMap()))
                .thenThrow(new IllegalStateException("无法解析容器 ID（容器未运行或查询失败）: 107"));
    }

    @Test
    @DisplayName("Docker Compose 控制台合并 runtimeMetadata 后再解析容器")
    void afterConnectionEstablished_composeMergesRuntimeMetadataForContainerResolution() throws Exception {
        GameInstance instance = new GameInstance();
        instance.setId(107L);
        instance.setHostId(10L);
        instance.setDeployType("docker-compose");
        instance.setConfigInfo(new HashMap<>(Map.of("CONTAINER_NAME", "dnf_tw")));
        instance.setRuntimeMetadata(Map.of(
                "projectName", "game107",
                "containerId", "abc123",
                "containerName", "dnf_tw"));

        Host host = new Host();
        host.setId(10L);

        when(instanceMapper.selectById(107L)).thenReturn(instance);
        when(hostMapper.selectById(10L)).thenReturn(host);
        when(deployAccess.connect(host)).thenReturn(sshConnection);

        handler.afterConnectionEstablished(session);

        ArgumentCaptor<Map<String, Object>> metadataCaptor = ArgumentCaptor.forClass(Map.class);
        verify(containerIdResolver).resolve(any(InstanceVO.class), metadataCaptor.capture());
        Map<String, Object> metadata = metadataCaptor.getValue();
        assertEquals("game107", metadata.get("projectName"));
        assertEquals("abc123", metadata.get("containerId"));
        assertEquals("dnf_tw", metadata.get("CONTAINER_NAME"));

        ArgumentCaptor<TextMessage> messageCaptor = ArgumentCaptor.forClass(TextMessage.class);
        verify(session).sendMessage(messageCaptor.capture());
        assertTrue(messageCaptor.getValue().getPayload().contains("无法解析容器 ID"));
        verify(session).close();
    }

    @Test
    @DisplayName("前端顶层 resize 字段可直接调整 PTY 尺寸")
    void handleTextMessage_acceptsTopLevelResizeFields() throws Exception {
        GameInstance instance = new GameInstance();
        instance.setId(107L);
        instance.setHostId(10L);
        instance.setDeployType("docker-compose");
        instance.setConfigInfo(Map.of("containerId", "abc123"));

        Host host = new Host();
        host.setId(10L);

        ByteArrayOutputStream stdin = new ByteArrayOutputStream();
        when(containerIdResolver.resolve(any(InstanceVO.class), anyMap())).thenReturn("abc123");
        when(instanceMapper.selectById(107L)).thenReturn(instance);
        when(hostMapper.selectById(10L)).thenReturn(host);
        when(deployAccess.connect(host)).thenReturn(sshConnection);
        when(dockerExecConnector.openInteractive(host, "abc123"))
                .thenReturn(new DockerExecConnector.OpenedExec(sshConnection, execChannel));
        when(execChannel.getInvertedIn()).thenReturn(stdin);
        when(execChannel.getInvertedOut()).thenReturn(new ByteArrayInputStream(new byte[0]));
        when(execChannel.getInvertedErr()).thenReturn(new ByteArrayInputStream(new byte[0]));
        when(execChannel.isOpen()).thenReturn(true);
        doAnswer(invocation -> {
            handler.afterConnectionClosed(session, CloseStatus.NORMAL);
            return null;
        }).when(session).close();
        when(lifecycle.executor()).thenReturn(java.util.concurrent.Executors.newSingleThreadExecutor());
        ClientSession clientSession = mock(ClientSession.class);
        when(clientSession.isOpen()).thenReturn(true);
        when(sshConnection.session()).thenReturn(clientSession);

        handler.afterConnectionEstablished(session);
        handler.handleTextMessage(session,
                new TextMessage("{\"type\":\"resize\",\"cols\":125,\"rows\":22}"));

        verify(execChannel).sendWindowChange(125, 22);
        verify(execChannel, never()).sendWindowChange(80, 24);
        handler.afterConnectionClosed(session, CloseStatus.NORMAL);
    }
}
