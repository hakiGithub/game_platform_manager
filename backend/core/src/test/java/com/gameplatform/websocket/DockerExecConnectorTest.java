package com.gameplatform.websocket;

import com.gameplatform.deploy.DeploymentAccess;
import com.gameplatform.entity.Host;
import org.apache.sshd.client.channel.ChannelExec;
import org.apache.sshd.client.future.OpenFuture;
import org.apache.sshd.client.session.ClientSession;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Docker exec PTY 建连回归测试。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DockerExecConnectorTest {

    @Mock private DeploymentAccess deployAccess;
    @Mock private DeploymentAccess.SshConnection sshConnection;
    @Mock private ClientSession clientSession;
    @Mock private ChannelExec channel;
    @Mock private OpenFuture openFuture;

    private DockerExecConnector connector;

    @BeforeEach
    void setUp() throws Exception {
        connector = new DockerExecConnector(deployAccess);
        when(deployAccess.connect(any(Host.class))).thenReturn(sshConnection);
        when(sshConnection.session()).thenReturn(clientSession);
        when(clientSession.createExecChannel(any())).thenReturn(channel);
        when(channel.open()).thenReturn(openFuture);
        when(openFuture.verify(anyLong(), any(TimeUnit.class))).thenReturn(openFuture);
    }

    @Test
    @DisplayName("交互终端直接让 docker exec 使用 SSH PTY 并加载交互 shell")
    void openInteractive_usesDirectDockerExecPtyAndInteractiveShell() throws Exception {
        Host host = new Host();
        host.setId(10L);

        connector.openInteractive(host, "abc123", 172, 22);

        ArgumentCaptor<String> command = ArgumentCaptor.forClass(String.class);
        verify(clientSession).createExecChannel(command.capture());
        assertEquals("docker exec -it abc123 /bin/sh -c 'TERM=xterm-256color exec ${SHELL:-/bin/sh} -i'",
                command.getValue());
        verify(channel).setPtyType("xterm");
        verify(channel).setPtyColumns(172);
        verify(channel).setPtyLines(22);
    }
}
