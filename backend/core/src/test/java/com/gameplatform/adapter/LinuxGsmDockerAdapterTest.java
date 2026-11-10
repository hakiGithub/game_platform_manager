package com.gameplatform.adapter;

import com.gameplatform.entity.GameInstance;
import com.gameplatform.entity.Host;
import com.gameplatform.hostaccess.CommandResult;
import com.gameplatform.hostaccess.RemoteHost;
import com.gameplatform.mapper.GameInstanceMapper;
import com.gameplatform.mapper.HostMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class LinuxGsmDockerAdapterTest {

    @Mock
    private RemoteHost remoteHost;

    @Mock
    private HostMapper hostMapper;

    @Mock
    private GameInstanceMapper instanceMapper;

    private LinuxGsmDockerAdapter adapter;
    private Host host;

    @BeforeEach
    void setUp() {
        adapter = new LinuxGsmDockerAdapter();
        injectField(adapter, "remoteHost", remoteHost);
        injectField(adapter, "hostMapper", hostMapper);
        injectField(adapter, "instanceMapper", instanceMapper);

        GameInstance instance = new GameInstance();
        instance.setId(1L);
        instance.setHostId(1L);
        instance.setDeployType("linuxgsm-docker");
        lenient().when(instanceMapper.selectById(1L)).thenReturn(instance);

        host = new Host();
        host.setId(1L);
        host.setIpAddress("192.168.1.10");
        host.setSshPort(22);
        host.setSshUser("u");
        lenient().when(hostMapper.selectById(1L)).thenReturn(host);
        lenient().when(remoteHost.exec(eq(host), contains("printf %s"), eq(10000L))).thenReturn(okResult("/home/u"));
        lenient().when(remoteHost.exec(eq(host), contains("docker compose version"), eq(10000L)))
                .thenReturn(okResult("Docker Compose version v2"));
    }

    @Test
    void uninstall_successRemovesQuotedWorkDir() {
        when(remoteHost.exec(eq(host), contains("-p 'lgsm1' down"), eq(120000L))).thenReturn(okResult(""));
        when(remoteHost.exec(eq(host), contains("rm -rf"), eq(60000L))).thenReturn(okResult(""));

        Map<String, Object> config = new HashMap<>();
        config.put("workDir", "/home/u/games/lgsm 1");

        UninstallResult result = adapter.uninstallWithResult(
                1L, config, DeployProgressCallback.NO_OP);

        assertEquals(UninstallResult.Status.SUCCESS, result.status());
        assertNull(result.residualPath());
        verify(remoteHost).exec(eq(host), contains("rm -rf '/home/u/games/lgsm 1'"), eq(60000L));
    }

    @Test
    void uninstall_cleanupFailureReturnsPartialSuccessAndResidualPath() {
        when(remoteHost.exec(eq(host), contains("-p 'lgsm1' down"), eq(120000L))).thenReturn(okResult(""));
        when(remoteHost.exec(eq(host), contains("rm -rf"), eq(60000L)))
                .thenReturn(failedResult(1, "rm: cannot remove 'data': Permission denied"));

        Map<String, Object> config = new HashMap<>();
        config.put("workDir", "/home/u/games/lgsm-1");

        UninstallResult result = adapter.uninstallWithResult(
                1L, config, DeployProgressCallback.NO_OP);

        assertEquals(UninstallResult.Status.PARTIAL_SUCCESS, result.status());
        assertEquals("/home/u/games/lgsm-1", result.residualPath());
        assertTrue(result.message().contains("Permission denied"));
        verify(remoteHost, never()).exec(eq(host), contains("sudo"), anyLong());
    }

    // ==================== 与 docker-compose 风味共用的生命周期编排 ====================

    /**
     * 日志取回的 shortname 兜底曾是本风味独有，导致「日志取回」的修复只到达一种部署类型。
     * 现在两种风味共用 {@code projectLogs}，本用例锁住兜底行为。
     */
    @Test
    void getLogs_fallsBackToShortnameWhenServiceNameMissing() {
        when(remoteHost.exec(eq(host), contains("-p lgsm1 logs --no-color --tail 100 l4d2server"), anyLong()))
                .thenReturn(okResult("\u001B[32mserver started\u001B[0m"));

        Map<String, Object> config = new HashMap<>();
        config.put("workDir", "/home/u/games/lgsm-1");
        config.put("shortname", "l4d2server");

        String logs = adapter.getLogs(1L, config, 100);

        // ANSI 剥离也走共享实现，两种风味输出格式一致
        assertEquals("server started", logs);
    }

    /**
     * stop 走 compose 项目级停止（共享实现），与 docker 类部署语义一致。
     */
    @Test
    void stop_usesSharedComposeProjectStop() {
        when(remoteHost.exec(eq(host), contains("-p lgsm1 stop"), anyLong())).thenReturn(okResult(""));

        Map<String, Object> config = new HashMap<>();
        config.put("workDir", "/home/u/games/lgsm-1");

        assertTrue(adapter.stop(1L, config));
        verify(remoteHost).exec(eq(host), contains("cd /home/u/games/lgsm-1 && COMPOSE_HTTP_TIMEOUT=300"), anyLong());
    }

    /**
     * 端口覆盖注入与必需 CA 证书都由基础类的共享管线提供，本风味只声明「我要」。
     */
    @Test
    void flavourDeclaresSharedInjectionNeeds() {
        assertTrue(adapter.injectsPortMappings());
        assertTrue(adapter.requiresHostCaCert());
        assertEquals("LinuxGSM Docker", adapter.flavourLabel());
    }

    private void injectField(Object target, String fieldName, Object value) {
        try {
            var field = findField(target.getClass(), fieldName);
            field.setAccessible(true);
            field.set(target, value);
        } catch (Exception e) {
            throw new RuntimeException("Failed to inject field: " + fieldName, e);
        }
    }

    /**
     * 沿继承链向上查找字段声明（协作者字段可能位于共享基类上）
     */
    private static java.lang.reflect.Field findField(Class<?> type, String fieldName)
            throws NoSuchFieldException {
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                return c.getDeclaredField(fieldName);
            } catch (NoSuchFieldException ignored) {
                // 继续向父类查找
            }
        }
        throw new NoSuchFieldException(fieldName);
    }

    private CommandResult okResult(String output) {
        return result(0, output, null);
    }

    private CommandResult failedResult(int exitCode, String error) {
        return result(exitCode, null, error);
    }

    private CommandResult result(int exitCode, String output, String error) {
        CommandResult result = new CommandResult();
        result.setSuccess(exitCode == 0);
        result.setExitCode(exitCode);
        result.setOutput(output);
        result.setError(error);
        return result;
    }
}
