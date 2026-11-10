package com.gameplatform.adapter;

import com.gameplatform.hostaccess.CommandResult;
import com.gameplatform.hostaccess.RemoteHost;
import com.gameplatform.mapper.GameInstanceMapper;
import com.gameplatform.mapper.HostMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.yaml.snakeyaml.Yaml;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Docker Compose适配器测试类
 * 使用 Mockito 进行单元测试
 *
 * @author GamePlatform
 * @version 1.0.0
 */
@ExtendWith(MockitoExtension.class)
class DockerComposeAdapterTest {

    @Mock
    private RemoteHost remoteHost;

    @Mock
    private HostMapper hostMapper;

    @Mock
    private GameInstanceMapper instanceMapper;

    private DockerComposeAdapter dockerComposeAdapter;

    @BeforeEach
    void setUp() {
        dockerComposeAdapter = new DockerComposeAdapter();
        // 手动注入依赖
        injectField(dockerComposeAdapter, "remoteHost", remoteHost);
        injectField(dockerComposeAdapter, "hostMapper", hostMapper);
        injectField(dockerComposeAdapter, "instanceMapper", instanceMapper);
    }

    /**
     * 通过反射注入字段
     */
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

    private String generateEnvFileContent(Map<String, Object> config) {
        try {
            var method = findMethod(DockerComposeAdapter.class, "generateEnvFileContent", Map.class);
            method.setAccessible(true);
            return (String) method.invoke(dockerComposeAdapter, config);
        } catch (java.lang.reflect.InvocationTargetException e) {
            if (e.getCause() instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new RuntimeException("Failed to generate env file content", e.getCause());
        } catch (Exception e) {
            throw new RuntimeException("Failed to generate env file content", e);
        }
    }

    /**
     * 沿继承链向上查找方法声明（共用逻辑可能位于 {@link ComposeDeployFoundation} 上）
     */
    private static java.lang.reflect.Method findMethod(Class<?> type, String methodName, Class<?>... params)
            throws NoSuchMethodException {
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                return c.getDeclaredMethod(methodName, params);
            } catch (NoSuchMethodException ignored) {
                // 继续向父类查找
            }
        }
        throw new NoSuchMethodException(methodName);
    }

    @Test
    void generateEnvFileContent_usesUserValuesAndKeepsHiddenVariable() {
        Map<String, Object> config = new HashMap<>();
        config.put("variables", List.of(
                Map.of("name", "MYSQL_PORT", "defaultValue", "3000", "required", false),
                Map.of("name", "DNF_DB_ROOT_PASSWORD", "defaultValue", "88888888", "required", true),
                Map.of("name", "PUBLIC_IP", "defaultValue", "127.0.0.1", "required", true),
                Map.of("name", "GATE_AES_KEY", "defaultValue", "hidden-default", "required", false)
        ));
        config.put("MYSQL_PORT", 3010);
        config.put("DNF_DB_ROOT_PASSWORD", "custom-root-password");
        config.put("PUBLIC_IP", "192.168.111.253");

        String env = generateEnvFileContent(config);

        assertTrue(env.contains("MYSQL_PORT=3010\n"));
        assertTrue(env.contains("DNF_DB_ROOT_PASSWORD=custom-root-password\n"));
        assertTrue(env.contains("PUBLIC_IP=192.168.111.253\n"));
        assertTrue(env.contains("GATE_AES_KEY=hidden-default\n"));
    }

    @Test
    void generateEnvFileContent_rejectsEmptyRequiredVariable() {
        Map<String, Object> config = new HashMap<>();
        config.put("variables", List.of(
                Map.of("name", "PUBLIC_IP", "defaultValue", "", "required", true)
        ));

        RuntimeException error = assertThrows(RuntimeException.class,
                () -> generateEnvFileContent(config));
        assertTrue(error.getMessage().contains("PUBLIC_IP"));
    }

    @Test
    void testGetDeployType() {
        assertEquals(DeployAdapter.DeployType.DOCKER_COMPOSE, dockerComposeAdapter.getDeployType());
    }

    @Test
    void getStatus_includesExitedContainers() {
        com.gameplatform.entity.GameInstance instance = new com.gameplatform.entity.GameInstance();
        instance.setId(1L);
        instance.setHostId(1L);
        instance.setDeployType("docker-compose");
        when(instanceMapper.selectById(1L)).thenReturn(instance);

        com.gameplatform.entity.Host host = new com.gameplatform.entity.Host();
        host.setId(1L);
        host.setIpAddress("192.168.1.10");
        host.setSshPort(22);
        host.setSshUser("u");
        when(hostMapper.selectById(1L)).thenReturn(host);
        when(remoteHost.exec(eq(host), eq("docker compose version 2>/dev/null"), eq(10000L)))
                .thenReturn(okResult("Docker Compose version v2"));
        when(remoteHost.exec(eq(host), argThat(command -> command.contains(" ps -a")), anyLong()))
                .thenReturn(okResult("{\"State\":\"exited\"}"));

        Map<String, Object> config = new HashMap<>();
        config.put("workDir", "/home/u/games/dnf");
        config.put("projectName", "dnf-custom");

        assertEquals(DeployAdapter.InstanceStatus.STOPPED,
                dockerComposeAdapter.getStatus(1L, config));
    }

    @Test
    void deploy_upCommandSetsComposeHttpTimeout() {
        // 回归：docker-compose 对 daemon 的内部 60s HTTP 读超时
        // 在慢 create（大镜像/冷缓存）时会中断 up -d，须注入 COMPOSE_HTTP_TIMEOUT
        com.gameplatform.entity.GameInstance instance = new com.gameplatform.entity.GameInstance();
        instance.setId(1L);
        instance.setHostId(1L);
        instance.setDeployType("docker-compose");
        when(instanceMapper.selectById(1L)).thenReturn(instance);

        com.gameplatform.entity.Host host = new com.gameplatform.entity.Host();
        host.setId(1L);
        host.setIpAddress("192.168.1.10");
        host.setSshPort(22);
        host.setSshUser("u");
        when(hostMapper.selectById(1L)).thenReturn(host);

        Map<String, Object> config = new HashMap<>();
        config.put("composeTemplate", "services:\n  l4d2:\n    image: example/l4d2:latest\n");
        config.put("workDir", "/home/u/games/l4d2");

        CommandResult ok = new CommandResult();
        ok.setSuccess(true);
        ok.setOutput("0e42358fc43b");
        ok.setExitCode(0);
        when(remoteHost.exec(eq(host), anyString(), anyLong())).thenReturn(ok);
        lenient().when(remoteHost.upload(eq(host), anyString(), anyString())).thenReturn(true);

        dockerComposeAdapter.deploy(1L, config, DeployProgressCallback.NO_OP);

        verify(remoteHost, atLeastOnce()).exec(eq(host),
                contains("COMPOSE_HTTP_TIMEOUT=300"), anyLong());
    }

    @Test
    void testValidateEnvironmentWithInvalidHost() {
        // Mock: 主机不存在
        when(hostMapper.selectById(-1L)).thenReturn(null);

        // 测试无效的主机ID
        Map<String, Object> config = new HashMap<>();
        config.put("projectName", "test-project");

        boolean result = dockerComposeAdapter.validateEnvironment(-1L, config);
        assertFalse(result);

        // 验证 hostMapper 被调用
        verify(hostMapper, times(1)).selectById(-1L);
    }

    @Test
    void testValidateComposeContent() {
        // 测试有效的Compose内容
        String validCompose = """
                version: '3.8'
                services:
                  web:
                    image: nginx:latest
                    ports:
                      - "80:80"
                  db:
                    image: mysql:8.0
                    environment:
                      MYSQL_ROOT_PASSWORD: password
                """;

        assertTrue(dockerComposeAdapter.validateComposeContent(validCompose));

        // 测试无效的Compose内容
        String invalidCompose = """
                invalid yaml content
                """;

        assertFalse(dockerComposeAdapter.validateComposeContent(invalidCompose));

        // 测试缺少services的Compose内容
        String noServicesCompose = """
                version: '3.8'
                networks:
                  default:
                """;

        assertFalse(dockerComposeAdapter.validateComposeContent(noServicesCompose));
    }

    @Test
    void testGenerateComposeFile() {
        // 测试生成Compose文件
        Map<String, Object> config = new HashMap<>();

        // 服务配置
        List<Map<String, Object>> services = new ArrayList<>();

        Map<String, Object> webService = new HashMap<>();
        webService.put("name", "web");
        webService.put("image", "nginx:latest");
        webService.put("containerName", "web-server");
        webService.put("restart", "unless-stopped");

        // 端口
        List<Map<String, Object>> ports = new ArrayList<>();
        Map<String, Object> port1 = new HashMap<>();
        port1.put("hostPort", 80);
        port1.put("containerPort", 80);
        port1.put("protocol", "tcp");
        ports.add(port1);
        webService.put("ports", ports);

        // 卷
        List<Map<String, Object>> volumes = new ArrayList<>();
        Map<String, Object> volume1 = new HashMap<>();
        volume1.put("hostPath", "/data/nginx");
        volume1.put("containerPath", "/usr/share/nginx/html");
        volume1.put("mode", "ro");
        volumes.add(volume1);
        webService.put("volumes", volumes);

        // 环境变量
        Map<String, Object> env = new HashMap<>();
        env.put("NGINX_HOST", "localhost");
        env.put("NGINX_PORT", "80");
        webService.put("environment", env);

        services.add(webService);
        config.put("services", services);

        // 生成Compose文件
        String composeContent = dockerComposeAdapter.generateComposeFile(config);
        assertNotNull(composeContent);
        assertTrue(composeContent.contains("version"));
        assertTrue(composeContent.contains("services"));
        assertTrue(composeContent.contains("web"));

        // 验证生成的YAML
        Yaml yaml = new Yaml();
        Map<String, Object> parsed = yaml.load(composeContent);
        assertNotNull(parsed);
        assertTrue(parsed.containsKey("services"));
    }

    @Test
    void testComposeConfigStructure() {
        // 测试Compose配置结构
        Map<String, Object> config = new HashMap<>();

        // 项目配置
        config.put("projectName", "game-stack");
        config.put("workDir", "/opt/games");

        // 服务配置
        List<Map<String, Object>> services = new ArrayList<>();

        Map<String, Object> gameService = new HashMap<>();
        gameService.put("name", "minecraft");
        gameService.put("image", "itzg/minecraft-server:latest");
        gameService.put("containerName", "minecraft-server");
        gameService.put("restart", "unless-stopped");

        // 端口映射
        List<Map<String, Object>> ports = new ArrayList<>();
        Map<String, Object> gamePort = new HashMap<>();
        gamePort.put("hostPort", 25565);
        gamePort.put("containerPort", 25565);
        gamePort.put("protocol", "tcp");
        ports.add(gamePort);
        gameService.put("ports", ports);

        // 卷挂载
        List<Map<String, Object>> volumes = new ArrayList<>();
        Map<String, Object> dataVolume = new HashMap<>();
        dataVolume.put("hostPath", "/data/minecraft");
        dataVolume.put("containerPath", "/data");
        dataVolume.put("mode", "rw");
        volumes.add(dataVolume);
        gameService.put("volumes", volumes);

        // 环境变量
        Map<String, Object> environment = new HashMap<>();
        environment.put("EULA", "TRUE");
        environment.put("MEMORY", "2G");
        gameService.put("environment", environment);

        // 依赖
        List<String> dependsOn = Arrays.asList("db");
        gameService.put("dependsOn", dependsOn);

        services.add(gameService);
        config.put("services", services);

        assertNotNull(config.get("projectName"));
        assertNotNull(config.get("services"));
        assertEquals(1, ((List<?>) config.get("services")).size());
    }

    @Test
    void testDeployTypeEnum() {
        // 测试部署类型枚举
        assertEquals("docker-compose", DeployAdapter.DeployType.DOCKER_COMPOSE.getCode());
        assertEquals("Docker Compose部署", DeployAdapter.DeployType.DOCKER_COMPOSE.getDescription());

        // 测试从代码获取枚举
        DeployAdapter.DeployType type = DeployAdapter.DeployType.fromCode("docker-compose");
        assertEquals(DeployAdapter.DeployType.DOCKER_COMPOSE, type);
    }

    @Test
    void uninstall_existingPath_whenCleanupFails_returnsPartialSuccessAndKeepsResidualPath() {
        com.gameplatform.entity.GameInstance instance = new com.gameplatform.entity.GameInstance();
        instance.setId(1L);
        instance.setHostId(1L);
        instance.setDeployType("docker-compose");
        when(instanceMapper.selectById(1L)).thenReturn(instance);

        com.gameplatform.entity.Host host = new com.gameplatform.entity.Host();
        host.setId(1L);
        host.setIpAddress("192.168.1.10");
        host.setSshPort(22);
        host.setSshUser("u");
        when(hostMapper.selectById(1L)).thenReturn(host);
        CommandResult down = okResult("");
        CommandResult cleanup = failedResult(1, "rm: cannot remove root-owned data");
        lenient().when(remoteHost.exec(eq(host), contains("printf %s"), eq(10000L)))
                .thenReturn(okResult("/home/u"));
        when(remoteHost.exec(eq(host), contains("docker compose version"), eq(10000L)))
                .thenReturn(okResult("Docker Compose version v2"));
        when(remoteHost.exec(eq(host), contains("COMPOSE_HTTP_TIMEOUT=300"), eq(120000L)))
                .thenReturn(down);
        when(remoteHost.exec(eq(host), contains("rm -rf"), eq(60000L))).thenReturn(cleanup);

        Map<String, Object> config = new HashMap<>();
        config.put("workDir", "/home/u/games/dnf tw's");

        UninstallResult result = dockerComposeAdapter.uninstallWithResult(
                1L, config, DeployProgressCallback.NO_OP);

        assertEquals(UninstallResult.Status.PARTIAL_SUCCESS, result.status());
        assertEquals("/home/u/games/dnf tw's", result.residualPath());
        assertTrue(result.message().contains("cannot remove root-owned data"));
        verify(remoteHost, atLeastOnce()).exec(eq(host),
                contains("rm -rf '/home/u/games/dnf tw'\\''s'"), anyLong());
        verify(remoteHost, never()).exec(eq(host), contains("sudo"), anyLong());
    }

    @Test
    void uninstall_rootPath_isRejectedWithoutExecutingDelete() {
        com.gameplatform.entity.GameInstance instance = new com.gameplatform.entity.GameInstance();
        instance.setId(1L);
        instance.setHostId(1L);
        instance.setDeployType("docker-compose");
        when(instanceMapper.selectById(1L)).thenReturn(instance);

        com.gameplatform.entity.Host host = new com.gameplatform.entity.Host();
        host.setId(1L);
        host.setIpAddress("192.168.1.10");
        host.setSshPort(22);
        host.setSshUser("u");
        lenient().when(hostMapper.selectById(1L)).thenReturn(host);

        Map<String, Object> config = new HashMap<>();
        config.put("workDir", "/");

        UninstallResult result = dockerComposeAdapter.uninstallWithResult(
                1L, config, DeployProgressCallback.NO_OP);

        assertEquals(UninstallResult.Status.FAILED, result.status());
        assertTrue(result.message().contains("删除根目录"));
        verify(remoteHost, never()).exec(eq(host), contains("rm -rf"), anyLong());
    }

    @Test
    void uninstall_parentTraversal_isRejectedWithoutExecutingDelete() {
        com.gameplatform.entity.GameInstance instance = new com.gameplatform.entity.GameInstance();
        instance.setId(1L);
        instance.setHostId(1L);
        instance.setDeployType("docker-compose");
        when(instanceMapper.selectById(1L)).thenReturn(instance);

        com.gameplatform.entity.Host host = new com.gameplatform.entity.Host();
        host.setId(1L);
        host.setIpAddress("192.168.1.10");
        host.setSshPort(22);
        host.setSshUser("u");
        lenient().when(hostMapper.selectById(1L)).thenReturn(host);

        Map<String, Object> config = new HashMap<>();
        config.put("workDir", "/home/u/games/../");

        UninstallResult result = dockerComposeAdapter.uninstallWithResult(
                1L, config, DeployProgressCallback.NO_OP);

        assertEquals(UninstallResult.Status.FAILED, result.status());
        verify(remoteHost, never()).exec(eq(host), contains("rm -rf"), anyLong());
    }

    // ==================== 风味共用逻辑（同一 config，两条部署路径） ====================

    private static final String COMPOSE_WITH_VOLUMES = """
            services:
              game:
                image: some/game:latest
                volumes:
                  - ./data:/data
            """;

    /**
     * 同一 config，两条部署路径（docker-compose / linuxgsm-docker）必须得到同一份证书挂载。
     *
     * <p>这是「修一次只到达一种部署类型」的回归闸门：{@code mountHostCerts} 的解析与
     * 挂载写法只有一处实现，风味差异不能改变结果。
     */
    @Test
    void mountHostCerts_producesIdenticalMountsOnBothFlavours() {
        Map<String, Object> config = new HashMap<>();
        config.put("mountHostCerts", true);

        String viaCompose = injectCertsMount(dockerComposeAdapter, COMPOSE_WITH_VOLUMES, config);
        String viaLinuxGsm = injectCertsMount(new LinuxGsmDockerAdapter(), COMPOSE_WITH_VOLUMES, config);

        assertEquals(viaCompose, viaLinuxGsm);
        assertTrue(viaCompose.contains("/etc/ssl/certs/ca-certificates.crt:/etc/ssl/certs/ca-certificates.crt:ro"));
        assertTrue(viaCompose.contains("/etc/hosts:/etc/hosts:ro"));
    }

    /**
     * 证书挂载注入是幂等的：重复规范化不会写出重复挂载项。
     */
    @Test
    void mountHostCerts_isIdempotent() {
        Map<String, Object> config = new HashMap<>();
        config.put("mountHostCerts", true);

        String once = injectCertsMount(dockerComposeAdapter, COMPOSE_WITH_VOLUMES, config);
        String twice = injectCertsMount(dockerComposeAdapter, once, config);

        assertEquals(once, twice);
        assertEquals(1, countOccurrences(twice, "/etc/ssl/certs/ca-certificates.crt:ro"));
    }

    /**
     * 只有 LinuxGSM 风味要求无条件 CA 证书；docker-compose 风味不乱加。
     */
    @Test
    void unconditionalCaCert_onlyForFlavourThatRequiresIt() {
        LinuxGsmDockerAdapter lgsm = new LinuxGsmDockerAdapter();
        assertTrue(lgsm.requiresHostCaCert());
        assertTrue(lgsm.injectsPortMappings());
        assertFalse(dockerComposeAdapter.requiresHostCaCert());
        assertFalse(dockerComposeAdapter.injectsPortMappings());
    }

    /**
     * 日志服务名的 shortname 兜底现在是两种风味共有的（曾经只长在 LinuxGSM 一侧）。
     */
    @Test
    void logServiceName_shortnameFallbackIsSharedByBothFlavours() {
        Map<String, Object> config = Map.of("shortname", "l4d2server");

        assertEquals("l4d2server", dockerComposeAdapter.logServiceName(config));
        assertEquals("l4d2server", new LinuxGsmDockerAdapter().logServiceName(config));
    }

    private String injectCertsMount(ComposeDeployFoundation adapter, String content, Map<String, Object> config) {
        try {
            var method = findMethod(adapter.getClass(), "injectHostCertsMount", String.class, Map.class);
            method.setAccessible(true);
            return (String) method.invoke(adapter, content, config);
        } catch (Exception e) {
            throw new RuntimeException("Failed to inject certs mount", e);
        }
    }

    private static int countOccurrences(String haystack, String needle) {
        int count = 0;
        for (int idx = haystack.indexOf(needle); idx >= 0; idx = haystack.indexOf(needle, idx + needle.length())) {
            count++;
        }
        return count;
    }

    private CommandResult okResult(String output) {
        CommandResult result = new CommandResult();
        result.setSuccess(true);
        result.setExitCode(0);
        result.setOutput(output);
        return result;
    }

    private CommandResult failedResult(int exitCode, String error) {
        CommandResult result = new CommandResult();
        result.setSuccess(false);
        result.setExitCode(exitCode);
        result.setError(error);
        return result;
    }
}
