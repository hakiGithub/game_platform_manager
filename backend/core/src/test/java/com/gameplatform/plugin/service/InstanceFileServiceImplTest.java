package com.gameplatform.plugin.service;

import com.gameplatform.common.exception.BusinessException;
import com.gameplatform.deploy.DeploymentAccess;
import com.gameplatform.entity.Host;
import com.gameplatform.hostaccess.CommandResult;
import com.gameplatform.hostaccess.RemoteHost;
import com.gameplatform.mapper.GameMetadataMapper;
import com.gameplatform.mapper.HostMapper;
import com.gameplatform.plugin.service.FileAccessService.FileInfo;
import com.gameplatform.vo.InstanceVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * {@link InstanceFileServiceImpl} 单元测试。
 *
 * <p>通过 Mockito mock 依赖（InstanceQueryService、FileAccessService、RemoteHost、HostMapper），
 * 验证 Native（linuxgsm）路由委托、路径校验、摘要计算等行为。
 *
 * <p>说明：测试中 Host 的 sshPassword/sshPrivateKey 均设为 null，避免触发 AesUtil.decrypt。
 *
 * @author GamePlatform
 * @version 1.0.0
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("InstanceFileServiceImpl 单元测试")
class InstanceFileServiceImplTest {

    @Mock private InstanceQueryService instanceQueryService;
    @Mock private FileAccessService fileAccessService;
    @Mock private RemoteHost remoteHost;
    @Mock private HostMapper hostMapper;
    @Mock private GameMetadataMapper gameMetadataMapper;

    private InstanceFileServiceImpl service;

    private InstanceVO nativeInstance;
    private Host host;

    @BeforeEach
    void setUp() {
        nativeInstance = new InstanceVO();
        nativeInstance.setId(1L);
        nativeInstance.setHostId(10L);
        nativeInstance.setDeployType("linuxgsm");
        nativeInstance.setInstallPath("/home/gameserver/instance_1");

        host = new Host();
        host.setIpAddress("192.168.1.100");
        host.setSshPort(22);
        host.setSshUser("gameserver");
        // 设为 null 以避免触发 AesUtil.decrypt
        host.setSshPassword(null);
        host.setSshPrivateKey(null);

        // 凭据解析/分类走真实 DeploymentAccess（真实语义由 DeploymentAccessTest 锁定）
        service = new InstanceFileServiceImpl(instanceQueryService, fileAccessService, remoteHost,
                new DeploymentAccess(hostMapper), new ContainerIdResolver(remoteHost),
                gameMetadataMapper);
    }

    // ===== Native 路由测试 =====

    @Test
    @DisplayName("Native readTextFile 委托 FileAccessService")
    void readTextFile_native_delegatesToFileAccessService() {
        when(instanceQueryService.getInstanceById(1L)).thenReturn(nativeInstance);
        when(fileAccessService.readTextFile(eq(10L), anyString(), any()))
            .thenReturn("server config content");

        String result = service.readTextFile(1L, "cfg/server.cfg");

        assertEquals("server config content", result);
        verify(fileAccessService).readTextFile(
            eq(10L), eq("/home/gameserver/instance_1/cfg/server.cfg"), any());
    }

    @Test
    @DisplayName("Native readTextFile(charset) 委托带编码")
    void readTextFile_nativeWithCharset_delegatesWithCharset() {
        when(instanceQueryService.getInstanceById(1L)).thenReturn(nativeInstance);
        when(fileAccessService.readTextFile(eq(10L), anyString(), eq(StandardCharsets.UTF_8)))
            .thenReturn("utf8 content");

        String result = service.readTextFile(1L, "cfg/server.cfg", StandardCharsets.UTF_8);

        assertEquals("utf8 content", result);
        verify(fileAccessService).readTextFile(
            eq(10L), eq("/home/gameserver/instance_1/cfg/server.cfg"), eq(StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("Native writeTextFile 委托 FileAccessService")
    void writeTextFile_native_delegatesToFileAccessService() {
        when(instanceQueryService.getInstanceById(1L)).thenReturn(nativeInstance);

        service.writeTextFile(1L, "cfg/server.cfg", "content");

        verify(fileAccessService).writeTextFile(
            10L, "/home/gameserver/instance_1/cfg/server.cfg", "content",
            java.nio.charset.Charset.defaultCharset());
    }

    @Test
    @DisplayName("Native writeTextFile(charset) 将编码传给 FileAccessService")
    void writeTextFile_nativeWithCharset_delegatesWithCharset() {
        when(instanceQueryService.getInstanceById(1L)).thenReturn(nativeInstance);

        service.writeTextFile(1L, "cfg/server.cfg", "中文", StandardCharsets.UTF_8);

        verify(fileAccessService).writeTextFile(
            10L, "/home/gameserver/instance_1/cfg/server.cfg",
            "中文", StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("Native exists 委托 FileAccessService")
    void exists_native_delegatesToFileAccessService() {
        when(instanceQueryService.getInstanceById(1L)).thenReturn(nativeInstance);
        when(fileAccessService.exists(10L, "/home/gameserver/instance_1/cfg/server.cfg"))
            .thenReturn(true);

        assertTrue(service.exists(1L, "cfg/server.cfg"));
    }

    @Test
    @DisplayName("Native listFiles 委托 FileAccessService")
    void listFiles_native_delegatesToFileAccessService() {
        when(instanceQueryService.getInstanceById(1L)).thenReturn(nativeInstance);
        FileInfo fi = new FileInfo();
        fi.setName("server.cfg");
        when(fileAccessService.listFiles(10L, "/home/gameserver/instance_1/cfg"))
            .thenReturn(List.of(fi));

        List<FileInfo> result = service.listFiles(1L, "cfg");

        assertEquals(1, result.size());
        assertEquals("server.cfg", result.get(0).getName());
    }

    @Test
    @DisplayName("Native deleteFile 委托 FileAccessService")
    void deleteFile_native_delegatesToFileAccessService() {
        when(instanceQueryService.getInstanceById(1L)).thenReturn(nativeInstance);

        service.deleteFile(1L, "cfg/server.cfg");

        verify(fileAccessService).deleteFile(10L, "/home/gameserver/instance_1/cfg/server.cfg");
    }

    // ===== 路径校验测试 =====

    @Test
    @DisplayName("相对路径禁止包含 ..（抛 IllegalArgumentException）")
    void validateRelativePath_rejectsDoubleDot() {
        when(instanceQueryService.getInstanceById(1L)).thenReturn(nativeInstance);

        assertThrows(IllegalArgumentException.class, () ->
            service.readTextFile(1L, "../../etc/passwd"));
    }

    @Test
    @DisplayName("相对路径多斜线被规范化，前导 ./ 被剥离")
    void validateRelativePath_normalizesPath() {
        when(instanceQueryService.getInstanceById(1L)).thenReturn(nativeInstance);
        // 实现折叠多斜线、剥离前后 "/"、剥离前导 "./" 与段内 "/./"，resolvedPath 归一化为
        // "/home/gameserver/instance_1/a/b/c"
        when(fileAccessService.readTextFile(eq(10L),
                eq("/home/gameserver/instance_1/a/b/c"), any()))
            .thenReturn("content");

        String result = service.readTextFile(1L, "./a//b///c");

        assertEquals("content", result);
    }

    @Test
    @DisplayName("实例不存在时抛 IllegalArgumentException")
    void resolveRoute_throwsWhenInstanceNotFound() {
        when(instanceQueryService.getInstanceById(999L)).thenReturn(null);

        assertThrows(IllegalArgumentException.class, () ->
            service.readTextFile(999L, "any"));
    }

    @Test
    @DisplayName("不支持的部署类型抛 BusinessException（DeploymentAccess.classify 快速失败）")
    void resolveRoute_throwsForUnsupportedDeployType() {
        InstanceVO unsupported = new InstanceVO();
        unsupported.setId(3L);
        unsupported.setHostId(30L);
        unsupported.setDeployType("unknown");
        when(instanceQueryService.getInstanceById(3L)).thenReturn(unsupported);

        assertThrows(BusinessException.class, () ->
            service.readTextFile(3L, "any"));
    }

    // ===== 摘要计算测试 =====

    @Test
    @DisplayName("Native computeDigest(MD5) 执行 md5sum 命令")
    void computeDigest_native_executesMd5sum() {
        when(instanceQueryService.getInstanceById(1L)).thenReturn(nativeInstance);
        when(hostMapper.selectById(10L)).thenReturn(host);
        CommandResult result = mock(CommandResult.class);
        when(result.getExitCode()).thenReturn(0);
        when(result.getOutput()).thenReturn(
            "d41d8cd98f00b204e9800998ecf8427e  /path/file\n");
        when(remoteHost.exec(eq(10L), anyString()))
            .thenReturn(result);

        String digest = service.computeDigest(1L, "cfg/server.cfg", "MD5");

        assertEquals("d41d8cd98f00b204e9800998ecf8427e", digest);
        verify(remoteHost).exec(eq(10L),
                eq("md5sum /home/gameserver/instance_1/cfg/server.cfg"));
    }

    @Test
    @DisplayName("非法算法名（含 ; 与空格）抛 IllegalArgumentException")
    void computeDigest_throwsForInvalidAlgorithmName() {
        assertThrows(IllegalArgumentException.class, () ->
            service.computeDigest(1L, "any", "md5; rm -rf /"));
    }

    @Test
    @DisplayName("md5sum 命令不存在（exit code 127）抛 UnsupportedOperationException")
    void computeDigest_native_throwsWhenCommandNotFound() {
        when(instanceQueryService.getInstanceById(1L)).thenReturn(nativeInstance);
        when(hostMapper.selectById(10L)).thenReturn(host);
        CommandResult result = mock(CommandResult.class);
        when(result.getExitCode()).thenReturn(127);
        when(remoteHost.exec(eq(10L), anyString()))
            .thenReturn(result);

        assertThrows(UnsupportedOperationException.class, () ->
            service.computeDigest(1L, "cfg/server.cfg", "MD5"));
    }

    @Test
    @DisplayName("SHA-256 映射为 sha256sum（回归：不能生成 sha-256sum）")
    void computeDigest_sha256_executesSha256sum() {
        when(instanceQueryService.getInstanceById(1L)).thenReturn(nativeInstance);
        when(hostMapper.selectById(10L)).thenReturn(host);
        CommandResult result = mock(CommandResult.class);
        when(result.getExitCode()).thenReturn(0);
        when(result.getOutput()).thenReturn(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855  /path/file\n");
        when(remoteHost.exec(eq(10L), anyString())).thenReturn(result);

        String digest = service.computeDigest(1L, "cfg/server.cfg", "SHA-256");

        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", digest);
        verify(remoteHost).exec(eq(10L),
            eq("sha256sum /home/gameserver/instance_1/cfg/server.cfg"));
    }

    @Test
    @DisplayName("Docker computeDigest 对 docker cp 的宿主临时文件执行 sha256sum")
    void computeDigest_docker_hashesHostTemporaryFile() {
        InstanceVO dockerInstance = new InstanceVO();
        dockerInstance.setId(3L);
        dockerInstance.setHostId(10L);
        dockerInstance.setDeployType("docker");
        dockerInstance.setConfigInfo(Map.of("containerId", "abc123", "containerWorkDir", "/data"));
        when(instanceQueryService.getInstanceById(3L)).thenReturn(dockerInstance);
        when(hostMapper.selectById(10L)).thenReturn(host);

        CommandResult cp = mock(CommandResult.class);
        CommandResult sum = mock(CommandResult.class);
        CommandResult cleanup = mock(CommandResult.class);
        when(cp.getExitCode()).thenReturn(0);
        when(sum.getExitCode()).thenReturn(0);
        when(sum.getOutput()).thenReturn(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855  /tmp/file\n");
        when(cleanup.getExitCode()).thenReturn(0);
        when(remoteHost.exec(eq(10L), contains("docker cp "))).thenReturn(cp);
        when(remoteHost.exec(eq(10L), startsWith("sha256sum /tmp/.gp-digest-")))
            .thenReturn(sum);
        when(remoteHost.exec(eq(10L), startsWith("rm -f /tmp/.gp-digest-")))
            .thenReturn(cleanup);

        String digest = service.computeDigest(3L, "dp/app.so", "SHA-256");

        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", digest);
        verify(remoteHost).exec(eq(10L), contains("docker cp abc123:'/data/dp/app.so'"));
        verify(remoteHost).exec(eq(10L), startsWith("sha256sum /tmp/.gp-digest-"));
    }

    @Test
    @DisplayName("Docker writeTextFile 大内容走 SFTP 临时文件 + docker cp（回归：Argument list too long）")
    void writeTextFile_docker_largeContentUsesSftpAndCp() {
        InstanceVO dockerInstance = new InstanceVO();
        dockerInstance.setId(3L);
        dockerInstance.setHostId(10L);
        dockerInstance.setDeployType("docker");
        dockerInstance.setConfigInfo(Map.of("containerId", "abc123", "containerWorkDir", "/l4d2"));
        when(instanceQueryService.getInstanceById(3L)).thenReturn(dockerInstance);
        when(hostMapper.selectById(10L)).thenReturn(host);

        CommandResult ok = mock(CommandResult.class);
        when(ok.getExitCode()).thenReturn(0);
        when(remoteHost.exec(eq(10L), anyString()))
            .thenReturn(ok);

        String big = "x".repeat(200_000);
        service.writeTextFile(3L, "cfg/x.yaml", big, StandardCharsets.UTF_8);

        // 大内容必须经 SFTP 流式写入宿主临时文件，绝不内联进 docker exec 命令参数
        verify(fileAccessService).writeTextFile(
            eq(10L), contains("/tmp/.gp-write-"), eq(big), eq(StandardCharsets.UTF_8));
        verify(remoteHost, atLeastOnce()).exec(eq(10L), contains("docker cp "));
    }

    @Test
    @DisplayName("Docker 上传可在容器停止时通过宿主临时文件设置权限")
    void uploadLocalFile_docker_setsModeOnHostTemporaryFileBeforeCopy() {
        InstanceVO dockerInstance = new InstanceVO();
        dockerInstance.setId(3L);
        dockerInstance.setHostId(10L);
        dockerInstance.setDeployType("docker");
        dockerInstance.setConfigInfo(Map.of("containerId", "abc123", "containerWorkDir", "/data"));
        when(instanceQueryService.getInstanceById(3L)).thenReturn(dockerInstance);
        when(hostMapper.selectById(10L)).thenReturn(host);
        when(remoteHost.upload(eq(10L), eq("/local/app.so"), anyString(), isNull()))
                .thenReturn(true);
        CommandResult ok = mock(CommandResult.class);
        when(ok.getExitCode()).thenReturn(0);
        when(remoteHost.exec(eq(10L), anyString())).thenReturn(ok);

        service.uploadLocalFile(3L, "dp/app.so", "/local/app.so", 0755, null);

        verify(remoteHost).exec(eq(10L), startsWith("chmod 0755 '/tmp/.gp-upload-"));
        verify(remoteHost).exec(eq(10L), contains("docker cp "));
    }

    @Test
    @DisplayName("Docker listFiles 使用 find 输出权限与大小")
    void listFiles_docker_usesFindPermissionsAndSize() {
        InstanceVO dockerInstance = new InstanceVO();
        dockerInstance.setId(3L);
        dockerInstance.setHostId(10L);
        dockerInstance.setDeployType("docker");
        dockerInstance.setConfigInfo(Map.of("containerId", "abc123", "containerWorkDir", "/l4d2"));
        when(instanceQueryService.getInstanceById(3L)).thenReturn(dockerInstance);
        when(hostMapper.selectById(10L)).thenReturn(host);

        CommandResult result = mock(CommandResult.class);
        when(result.getExitCode()).thenReturn(0);
        when(result.getOutput()).thenReturn(
                "f\t755\t4096\t1700000000.125\te2e-large-plugin.smx\n"
                        + "d\t750\t4096\t1700000001.000\tplugins\n");
        when(remoteHost.exec(eq(10L), contains("-printf")))
                .thenReturn(result);

        List<FileInfo> files = service.listFiles(3L, "plugins");

        assertEquals(2, files.size());
        assertEquals("e2e-large-plugin.smx", files.get(0).getName());
        assertEquals(4096L, files.get(0).getSize());
        assertEquals("rwxr-xr-x", files.get(0).getPermissions());
        assertFalse(files.get(0).isDirectory());
        assertTrue(files.get(1).isDirectory());
        assertEquals("rwxr-x---", files.get(1).getPermissions());
    }

    @Test
    @DisplayName("认领 Docker 实例合并 runtimeMetadata 的容器 ID")
    void listFiles_adoptedDockerInstanceUsesRuntimeMetadataContainerId() {
        InstanceVO dockerInstance = new InstanceVO();
        dockerInstance.setId(3L);
        dockerInstance.setHostId(10L);
        dockerInstance.setDeployType("docker");
        dockerInstance.setConfigInfo(Map.of("containerWorkDir", "/l4d2"));
        dockerInstance.setRuntimeMetadata(Map.of(
                "containerId", "adopted-container-id",
                "containerName", "l4d2"));
        when(instanceQueryService.getInstanceById(3L)).thenReturn(dockerInstance);
        when(hostMapper.selectById(10L)).thenReturn(host);

        CommandResult result = mock(CommandResult.class);
        when(result.getExitCode()).thenReturn(0);
        when(result.getOutput()).thenReturn(
                "d\t755\t4096\t1700000001.000\tplugins_store\n");
        when(remoteHost.exec(eq(10L), anyString()))
                .thenReturn(result);

        List<FileInfo> files = service.listFiles(3L, "left4dead2/addons/sourcemod");

        assertEquals(1, files.size());
        verify(remoteHost).exec(eq(10L), contains("docker exec adopted-container-id"));
    }

    @Test
    @DisplayName("Native tailText 使用 tail -n 与 grep -F 并安全转义搜索词")
    void tailText_native_usesTailAndGrepWithEscaping() {
        when(instanceQueryService.getInstanceById(1L)).thenReturn(nativeInstance);
        when(hostMapper.selectById(10L)).thenReturn(host);
        CommandResult result = mock(CommandResult.class);
        when(result.getExitCode()).thenReturn(0);
        when(result.getOutput()).thenReturn(Base64.getEncoder().encodeToString(
                "匹配行\n".getBytes(StandardCharsets.UTF_8)));
        when(remoteHost.exec(eq(10L), anyString())).thenReturn(result);

        String content = service.tailText(1L, "logs/L261020.log", 200,
                "quote ' | $HOME", StandardCharsets.UTF_8);

        assertEquals("匹配行\n", content);
        verify(remoteHost).exec(eq(10L), eq(
                "tail -n 200 -- '/home/gameserver/instance_1/logs/L261020.log' "
                        + "| grep -F -- 'quote '\\'' | $HOME' 2>/dev/null | base64 -w0 || true"));
    }

    @Test
    @DisplayName("Docker tailText 在容器内执行 tail -n 与 grep -F")
    void tailText_docker_executesInsideContainer() {
        InstanceVO dockerInstance = new InstanceVO();
        dockerInstance.setId(3L);
        dockerInstance.setHostId(10L);
        dockerInstance.setDeployType("docker");
        dockerInstance.setConfigInfo(Map.of("containerId", "abc123", "containerWorkDir", "/l4d2"));
        when(instanceQueryService.getInstanceById(3L)).thenReturn(dockerInstance);
        when(hostMapper.selectById(10L)).thenReturn(host);
        CommandResult result = mock(CommandResult.class);
        when(result.getExitCode()).thenReturn(0);
        when(result.getOutput()).thenReturn(Base64.getEncoder().encodeToString(
                "容器匹配\n".getBytes(StandardCharsets.UTF_8)));
        when(remoteHost.exec(eq(10L), anyString())).thenReturn(result);

        String content = service.tailText(3L, "left4dead2/addons/sourcemod/logs/L261020.log",
                300, "error | warning", StandardCharsets.UTF_8);

        assertEquals("容器匹配\n", content);
        verify(remoteHost).exec(eq(10L), contains(
                "docker exec abc123 sh -c 'tail -n 300 -- "
                        + "'\\''/l4d2/left4dead2/addons/sourcemod/logs/L261020.log'\\'' "
                        + "| grep -F -- '\\''error | warning'\\'' 2>/dev/null | base64 -w0 || true'"));
    }

    @Test
    @DisplayName("Native tailText 用指定字符集解码 Base64 内容")
    void tailText_native_decodesBase64WithRequestedCharset() {
        when(instanceQueryService.getInstanceById(1L)).thenReturn(nativeInstance);
        when(hostMapper.selectById(10L)).thenReturn(host);
        CommandResult result = mock(CommandResult.class);
        when(result.getExitCode()).thenReturn(0);
        when(result.getOutput()).thenReturn(Base64.getEncoder().encodeToString(
                "中文日志\n".getBytes(java.nio.charset.Charset.forName("GBK"))));
        when(remoteHost.exec(eq(10L), anyString())).thenReturn(result);

        String content = service.tailText(1L, "logs/L261020.log", 100,
                null, java.nio.charset.Charset.forName("GBK"));

        assertEquals("中文日志\n", content);
    }
}
