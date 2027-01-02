package com.gameplatform.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gameplatform.common.exception.BusinessException;
import com.gameplatform.entity.GameInstance;
import com.gameplatform.entity.GameMetadata;
import com.gameplatform.entity.Host;
import com.gameplatform.mapper.GameInstanceMapper;
import com.gameplatform.mapper.GameMetadataMapper;
import com.gameplatform.mapper.HostMapper;
import com.gameplatform.plugin.service.PluginFrameworkService;
import com.gameplatform.vo.ServerBrowserItemVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ServerBrowserServiceImplTest {

    @Mock private GameInstanceMapper instanceMapper;
    @Mock private GameMetadataMapper gameMetadataMapper;
    @Mock private HostMapper hostMapper;
    @Mock private PluginFrameworkService pluginFrameworkService;
    @InjectMocks private ServerBrowserServiceImpl service;

    private Host host;
    private GameMetadata l4d2Game;

    @BeforeEach
    void setUp() {
        host = new Host();
        host.setId(10L);
        host.setHostName("VPS-上海");
        host.setIpAddress("10.0.0.8");

        l4d2Game = new GameMetadata();
        l4d2Game.setId(20L);
        l4d2Game.setGameCode("l4d2");
        l4d2Game.setGameName("求生之路2");
        l4d2Game.setDescription("四人合作丧尸射击游戏");
        l4d2Game.setIconUrl("/icons/l4d2.jpg");
        l4d2Game.setDefaultPort(27015);
        l4d2Game.setDeployConfig(new HashMap<>(Map.of("connection", new HashMap<>(Map.of(
                "type", "steam", "steamAppId", 550
        )))));
    }

    private GameInstance instance(long id, String name, String gameCode, int status) {
        GameInstance instance = new GameInstance();
        instance.setId(id);
        instance.setInstanceName(name);
        instance.setHostId(10L);
        instance.setGameId(20L);
        instance.setGameCode(gameCode);
        instance.setDeployType("docker");
        instance.setRunStatus(status);
        instance.setOnlinePlayers(6);
        instance.setPortConfig(new HashMap<>(Map.of("game", 27016)));
        instance.setConfigInfo(new HashMap<>(Map.of("rconPassword", "super-secret-rcon", "maxPlayers", 16)));
        instance.setUpdateTime(LocalDateTime.of(2027, 1, 2, 12, 0));
        return instance;
    }

    private void stubCatalog(List<GameInstance> instances) {
        when(instanceMapper.selectList(null)).thenReturn(instances);
        when(hostMapper.selectList(null)).thenReturn(List.of(host));
        when(gameMetadataMapper.selectList(null)).thenReturn(List.of(l4d2Game));
    }

    @Test
    void steamServerBuildsSteamUriAndCommandWithoutLeakingConfigSecrets() throws Exception {
        GameInstance running = instance(1L, "合作战役服", "l4d2", 1);
        stubCatalog(List.of(running));
        when(pluginFrameworkService.getPluginIconUrl("l4d2")).thenReturn("/plugin-icons/l4d2.png");

        List<ServerBrowserItemVO> result = service.listServers(null, null, null);

        assertEquals(1, result.size());
        ServerBrowserItemVO vo = result.get(0);
        assertTrue(vo.getConnectable());
        assertEquals("10.0.0.8:27016", vo.getEndpoint());
        assertEquals("steam://connect/10.0.0.8:27016", vo.getLaunchUrl());
        assertEquals("connect 10.0.0.8:27016", vo.getConnectCommand());
        assertEquals(550L, vo.getSteamAppId());
        assertEquals("四人合作丧尸射击游戏", vo.getDescription());
        assertEquals("/plugin-icons/l4d2.png", vo.getIconUrl());
        assertEquals(6, vo.getOnlinePlayers());
        assertEquals(16, vo.getMaxPlayers());
        String json = new ObjectMapper().registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule())
                .writeValueAsString(vo);
        assertFalse(json.contains("super-secret-rcon"));
        assertFalse(json.contains("configInfo"));
        assertFalse(json.contains("rconPassword"));
    }

    @Test
    void playerAddressOverrideAndIpv6FormattingTakePriority() {
        GameInstance overridden = instance(2L, "公网入口服", "l4d2", 1);
        overridden.getConfigInfo().put("connectAddress", "play.example.com");
        overridden.getConfigInfo().put("connectPort", 28015);
        GameInstance ipv6 = instance(3L, "IPv6服", "l4d2", 1);
        ipv6.setPortConfig(Map.of("game", 27015));
        host.setIpAddress("2001:db8::20");
        stubCatalog(List.of(overridden, ipv6));
        when(pluginFrameworkService.getPluginIconUrl("l4d2")).thenReturn(null);

        List<ServerBrowserItemVO> result = service.listServers("10.0", null, true);
        assertTrue(result.isEmpty(), "搜索不应误匹配已被公网域名覆盖的原始 SSH IP");
        result = service.listServers("公网", null, true);
        assertEquals(1, result.size());
        assertEquals("play.example.com:28015", result.get(0).getEndpoint());
        assertEquals("2001:db8::20", result.get(0).getHostIp());

        result = service.listServers("IPv6", null, true);
        assertEquals("[2001:db8::20]:27015", result.get(0).getEndpoint());
    }

    @Test
    void publicIpConfigKeyFallsBackWhenLoopbackAndFormatsPortFromInfo() {
        l4d2Game.getDeployConfig().put("connection", Map.of(
                "type", "copy", "addressConfigKey", "PUBLIC_IP", "portConfigInfoKey", "GAME_PORT"));
        GameInstance instance = instance(4L, "配置地址服", "l4d2", 1);
        instance.getConfigInfo().put("PUBLIC_IP", "127.0.0.1");
        instance.getConfigInfo().put("GAME_PORT", "25665");
        instance.setPortConfig(Map.of());
        stubCatalog(List.of(instance));
        when(pluginFrameworkService.getPluginIconUrl("l4d2")).thenReturn(null);

        ServerBrowserItemVO fallback = service.listServers(null, null, null).get(0);
        assertEquals("10.0.0.8:25665", fallback.getEndpoint());

        instance.getConfigInfo().put("PUBLIC_IP", "mc.example.com");
        ServerBrowserItemVO configured = service.listServers(null, null, null).get(0);
        assertEquals("mc.example.com:25665", configured.getEndpoint());
    }

    @Test
    void stoppedAndUninstalledRecordsAreHandledForConnectableFilterAndKeyword() {
        GameInstance running = instance(1L, "运行服", "l4d2", 1);
        GameInstance stopped = instance(2L, "停运服", "l4d2", 0);
        GameInstance uninstalled = instance(3L, "未安装", "l4d2", 7);
        stubCatalog(List.of(stopped, uninstalled, running));
        when(pluginFrameworkService.getPluginIconUrl("l4d2")).thenReturn(null);

        List<ServerBrowserItemVO> all = service.listServers(null, "l4d2", false);
        assertEquals(List.of("运行服", "停运服"), all.stream().map(ServerBrowserItemVO::getInstanceName).toList());
        assertFalse(all.get(1).getConnectable());
        assertEquals("实例当前已停止", all.get(1).getUnavailableReason());
        assertEquals(0, all.get(1).getOnlinePlayers());
        assertEquals(List.of("运行服"), service.listServers(null, null, true)
                .stream().map(ServerBrowserItemVO::getInstanceName).toList());
        assertTrue(service.listServers("不存在", null, false).isEmpty());
    }

    @Test
    void publicLobbyContainsOnlyConnectableServersAndStripsInternalFields() throws Exception {
        GameInstance running = instance(1L, "公开在线服", "l4d2", 1);
        running.setRemark("内部运维备注-secret");
        running.getConfigInfo().put("connectAddress", "play.example.com");
        GameInstance stopped = instance(2L, "公开离线服", "l4d2", 0);
        stubCatalog(List.of(stopped, running));
        when(pluginFrameworkService.getPluginIconUrl("l4d2")).thenReturn(null);

        var publicList = service.listPublicLobby();
        assertEquals(1, publicList.size());
        assertEquals("在线", publicList.get(0).getStatusText());

        assertEquals("play.example.com:27016", publicList.get(0).getEndpoint());
        assertEquals(27016, publicList.get(0).getPort());
        String json = new ObjectMapper().writeValueAsString(publicList);
        assertFalse(json.contains("hostIp"));
        assertFalse(json.contains("10.0.0.8"), json);
        assertFalse(json.contains("内部运维备注"));
        assertFalse(json.contains("super-secret-rcon"));
        assertFalse(json.contains("configuredConnectAddress"));
        assertFalse(json.contains("公开离线服"));
    }

    @Test
    void protocolAndUnsafeSchemeProfilesAreHandledSafely() {
        GameMetadata fivem = new GameMetadata();
        fivem.setId(30L);
        fivem.setGameCode("fivem");
        fivem.setGameName("FiveM");
        fivem.setDefaultPort(30120);
        fivem.setDeployConfig(Map.of("connection", Map.of(
                "type", "protocol",
                "launchTemplate", "fivem://connect/{endpoint}",
                "commandTemplate", "connect {endpoint}"
        )));
        GameMetadata evil = new GameMetadata();
        evil.setId(31L);
        evil.setGameCode("evil");
        evil.setGameName("Bad Scheme");
        evil.setDefaultPort(1234);
        evil.setDeployConfig(Map.of("connection", Map.of(
                "type", "protocol", "launchTemplate", "javascript:alert(1)"
        )));
        GameInstance fivemInstance = instance(4L, "fivem-main", "fivem", 1);
        fivemInstance.setGameId(30L);
        GameInstance evilInstance = instance(5L, "evil-main", "evil", 1);
        evilInstance.setGameId(31L);

        when(instanceMapper.selectList(null)).thenReturn(List.of(fivemInstance, evilInstance));
        when(hostMapper.selectList(null)).thenReturn(List.of(host));
        when(gameMetadataMapper.selectList(null)).thenReturn(List.of(fivem, evil));
        when(pluginFrameworkService.getPluginIconUrl(any())).thenReturn(null);

        List<ServerBrowserItemVO> items = service.listServers(null, null, false);
        ServerBrowserItemVO protocol = items.stream().filter(i -> "fivem".equals(i.getGameCode())).findFirst().orElseThrow();
        assertEquals("fivem://connect/10.0.0.8:27016", protocol.getLaunchUrl());
        assertEquals("connect 10.0.0.8:27016", protocol.getConnectCommand());
        ServerBrowserItemVO rejected = items.stream().filter(i -> "evil".equals(i.getGameCode())).findFirst().orElseThrow();
        assertNull(rejected.getLaunchUrl());
    }

    @Test
    void updateConnectionOverrideOnlyChangesOverrideKeysAndCanClearThem() {
        GameInstance existing = instance(9L, "可覆盖服", "l4d2", 1);
        when(instanceMapper.selectById(9L)).thenReturn(existing);
        when(gameMetadataMapper.selectById(20L)).thenReturn(l4d2Game);
        when(hostMapper.selectById(10L)).thenReturn(host);
        when(pluginFrameworkService.getPluginIconUrl("l4d2")).thenReturn(null);

        ServerBrowserItemVO updated = service.updateConnectionOverride(9L, " lobby.example.com ", 27099);
        ArgumentCaptor<GameInstance> captor = ArgumentCaptor.forClass(GameInstance.class);
        verify(instanceMapper, times(1)).updateById(captor.capture());
        GameInstance persisted = captor.getValue();
        assertEquals(9L, persisted.getId());
        assertEquals("lobby.example.com", persisted.getConfigInfo().get("connectAddress"));
        assertEquals(27099, persisted.getConfigInfo().get("connectPort"));
        assertEquals("super-secret-rcon", persisted.getConfigInfo().get("rconPassword"));
        assertEquals("lobby.example.com:27099", updated.getEndpoint());
        assertEquals("lobby.example.com", updated.getConfiguredConnectAddress());

        service.updateConnectionOverride(9L, "", null);
        assertFalse(existing.getConfigInfo().containsKey("connectAddress"));
        assertFalse(existing.getConfigInfo().containsKey("connectPort"));
    }

    @Test
    void updateConnectionOverrideRejectsInvalidInputAndMissingInstance() {
        when(instanceMapper.selectById(99L)).thenReturn(null);
        assertThrows(BusinessException.class, () -> service.updateConnectionOverride(99L, "example.com", null));
        GameInstance existing = instance(9L, "服", "l4d2", 1);
        when(instanceMapper.selectById(9L)).thenReturn(existing);
        assertThrows(BusinessException.class, () -> service.updateConnectionOverride(9L, "example.com:27015", null));
        assertThrows(BusinessException.class, () -> service.updateConnectionOverride(9L, "0.0.0.0", null));
        assertThrows(BusinessException.class, () -> service.updateConnectionOverride(9L, "::", null));
        assertThrows(BusinessException.class, () -> service.updateConnectionOverride(9L, "example.com", 70000));
        assertThrows(BusinessException.class, () -> service.updateConnectionOverride(9L, "", 27015));
        verify(instanceMapper, never()).updateById(any());
    }
}
