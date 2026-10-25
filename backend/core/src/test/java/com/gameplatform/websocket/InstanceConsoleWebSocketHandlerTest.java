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
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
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
}
