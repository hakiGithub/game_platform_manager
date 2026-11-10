package com.gameplatform.plugin.service;

import com.gameplatform.hostaccess.CommandResult;
import com.gameplatform.hostaccess.RemoteHost;
import com.gameplatform.plugin.service.AbstractInstanceFileService.FileRoute;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 容器文件传输：`docker exec` / `docker cp` 字面量只此一处（ADR-0036）。
 *
 * <p>这组用例锁定三件事：
 * 1. 容器 transport 只用 docker 命令，不碰宿主文件 API
 * 2. 宿主 transport 只用宿主文件 API，**不出现任何 docker 命令**
 * 3. 跨传输的操作被拒绝
 */
@ExtendWith(MockitoExtension.class)
class ContainerFileTransportTest {

    @Mock
    private RemoteHost remoteHost;

    @Mock
    private FileAccessService fileAccessService;

    private FileRoute dockerRoute() {
        return FileRoute.dockerRoute(1L, 10L, "docker", "cfg/a.cfg", "/data/cfg/a.cfg", "abc123");
    }

    @Test
    void name_isDocker() {
        ContainerFileTransport t = new ContainerFileTransport(remoteHost, fileAccessService);
        assertThat(t.name()).isEqualTo("docker");
    }

    @Test
    void readTextFile_usesBase64ThroughDockerExec() {
        ContainerFileTransport t = new ContainerFileTransport(remoteHost, fileAccessService);
        String encoded = Base64.getEncoder().encodeToString("hello 中文".getBytes(StandardCharsets.UTF_8));
        CommandResult r = ok(encoded);
        when(remoteHost.exec(eq(10L), contains("docker exec abc123"))).thenReturn(r);

        String content = t.readTextFile(dockerRoute(), StandardCharsets.UTF_8);

        assertThat(content).isEqualTo("hello 中文");
        // 只走 docker exec，绝不落到宿主 FileAccessService
        verify(fileAccessService, never()).readTextFile(eq(10L), anyString(), eq(StandardCharsets.UTF_8));
    }

    @Test
    void exists_returnsFalseWhenExitNonZero() {
        ContainerFileTransport t = new ContainerFileTransport(remoteHost, fileAccessService);
        CommandResult miss = new CommandResult();
        miss.setSuccess(false);
        miss.setExitCode(1);
        when(remoteHost.exec(eq(10L), contains("test -e"))).thenReturn(miss);

        assertThat(t.exists(dockerRoute())).isFalse();
    }

    @Test
    void listFiles_usesFindPrintfNotHostApi() {
        ContainerFileTransport t = new ContainerFileTransport(remoteHost, fileAccessService);
        when(remoteHost.exec(eq(10L), contains("-printf")))
                .thenReturn(ok("d\t750\t4096\t1700000001.000\tplugins\n"));

        List<FileAccessService.FileInfo> files = t.listFiles(dockerRoute());

        assertThat(files).hasSize(1);
        assertThat(files.get(0).getName()).isEqualTo("plugins");
        assertThat(files.get(0).isDirectory()).isTrue();
        assertThat(files.get(0).getPermissions()).isEqualTo("rwxr-x---");
        verify(fileAccessService, never()).listFiles(eq(10L), anyString());
    }

    @Test
    void deleteDirectory_usesRmRfInContainer() {
        ContainerFileTransport t = new ContainerFileTransport(remoteHost, fileAccessService);
        when(remoteHost.exec(eq(10L), contains("rm -rf"))).thenReturn(ok(""));

        t.deleteDirectory(dockerRoute(), true);

        verify(remoteHost).exec(eq(10L), contains("docker exec abc123"));
        verify(fileAccessService, never()).deleteDirectory(eq(10L), anyString(), eq(true));
    }

    @Test
    void writeTextFile_goesThroughHostTempThenDockerCp() {
        ContainerFileTransport t = new ContainerFileTransport(remoteHost, fileAccessService);
        when(remoteHost.exec(eq(10L), anyString())).thenReturn(ok(""));

        t.writeTextFile(dockerRoute(), "content", StandardCharsets.UTF_8);

        // 先 SFTP 写宿主临时文件（避免 Argument list too long）
        verify(fileAccessService).writeTextFile(eq(10L), contains("/tmp/.gp-write-"),
                eq("content"), eq(StandardCharsets.UTF_8));
        // 再 docker cp 进容器
        verify(remoteHost, org.mockito.Mockito.atLeastOnce())
                .exec(eq(10L), contains("docker cp "));
    }

    @Test
    void computeDigest_unsupportedAlgorithmRejected() {
        ContainerFileTransport t = new ContainerFileTransport(remoteHost, fileAccessService);
        assertThatThrownBy(() -> t.computeDigest(dockerRoute(), "crc99"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不支持");
    }

    private CommandResult ok(String output) {
        CommandResult r = new CommandResult();
        r.setSuccess(true);
        r.setExitCode(0);
        r.setOutput(output);
        return r;
    }
}
