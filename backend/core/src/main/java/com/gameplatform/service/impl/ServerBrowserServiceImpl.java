package com.gameplatform.service.impl;

import com.gameplatform.adapter.DeployAdapter.InstanceStatus;
import com.gameplatform.common.exception.BusinessException;
import com.gameplatform.entity.GameInstance;
import com.gameplatform.entity.GameMetadata;
import com.gameplatform.entity.Host;
import com.gameplatform.mapper.GameInstanceMapper;
import com.gameplatform.mapper.GameMetadataMapper;
import com.gameplatform.mapper.HostMapper;
import com.gameplatform.plugin.service.PluginFrameworkService;
import com.gameplatform.service.ServerBrowserService;
import com.gameplatform.vo.ServerBrowserItemVO;
import com.gameplatform.vo.PublicServerLobbyItemVO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class ServerBrowserServiceImpl implements ServerBrowserService {

    private static final List<String> DEFAULT_ADDRESS_KEYS =
            List.of("connectAddress", "publicAddress", "publicIp", "serverAddress");
    private static final Set<String> FORBIDDEN_SCHEMES =
            Set.of("javascript", "data", "vbscript", "file", "http", "https");
    private static final List<String> DEFAULT_MAX_PLAYER_KEYS =
            List.of("maxPlayers", "maxPlayerCount", "maxClients", "max_players", "MAX_PLAYERS");

    private final GameInstanceMapper instanceMapper;
    private final GameMetadataMapper gameMetadataMapper;
    private final HostMapper hostMapper;
    private final PluginFrameworkService pluginFrameworkService;

    @Override
    public List<ServerBrowserItemVO> listServers(String keyword, String gameCode, Boolean connectableOnly) {
        List<GameInstance> instances = instanceMapper.selectList(null).stream()
                .filter(instance -> !Integer.valueOf(InstanceStatus.NOT_INSTALLED.getCode()).equals(instance.getRunStatus()))
                .collect(Collectors.toCollection(ArrayList::new));
        if (instances.isEmpty()) {
            return List.of();
        }

        Map<Long, Host> hosts = hostMapper.selectList(null).stream()
                .collect(Collectors.toMap(Host::getId, Function.identity(), (a, b) -> a));
        Map<Long, GameMetadata> gamesById = new HashMap<>();
        Map<String, GameMetadata> gamesByCode = new HashMap<>();
        for (GameMetadata game : gameMetadataMapper.selectList(null)) {
            if (game.getId() != null) gamesById.put(game.getId(), game);
            if (game.getGameCode() != null) gamesByCode.put(game.getGameCode(), game);
        }
        Map<String, String> pluginIcons = new HashMap<>();

        String normalizedKeyword = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
        String normalizedGame = gameCode == null ? "" : gameCode.trim();
        boolean onlyConnectable = Boolean.TRUE.equals(connectableOnly);

        List<ServerBrowserItemVO> items = instances.stream()
                .map(instance -> toItem(instance,
                        resolveGame(instance, gamesById, gamesByCode),
                        hosts.get(instance.getHostId()), pluginIcons))
                .filter(item -> normalizedGame.isEmpty() || normalizedGame.equals(item.getGameCode()))
                .filter(item -> !onlyConnectable || Boolean.TRUE.equals(item.getConnectable()))
                .filter(item -> normalizedKeyword.isEmpty() || matchesKeyword(item, normalizedKeyword))
                .sorted(Comparator.comparing((ServerBrowserItemVO item) -> Boolean.TRUE.equals(item.getConnectable()) ? 0 : 1)
                        .thenComparing(ServerBrowserItemVO::getUpdateTime, Comparator.nullsLast(Comparator.reverseOrder()))
                        .thenComparing(ServerBrowserItemVO::getInstanceName, Comparator.nullsLast(String::compareTo)))
                .collect(Collectors.toList());
        return items;
    }

    @Override
    public List<PublicServerLobbyItemVO> listPublicLobby() {
        return listServers(null, null, true).stream()
                .filter(item -> Boolean.TRUE.equals(item.getConnectable()))
                .map(item -> PublicServerLobbyItemVO.builder()
                        .instanceId(item.getInstanceId())
                        .instanceName(item.getInstanceName())
                        .gameCode(item.getGameCode())
                        .gameName(item.getGameName())
                        .description(item.getDescription())
                        .iconUrl(item.getIconUrl())
                        .hostName(item.getHostName())
                        .status("running")
                        .statusText("在线")
                        .address(item.getAddress())
                        .port(item.getPort())
                        .endpoint(item.getEndpoint())
                        .connectionType(item.getConnectionType())
                        .steamAppId(item.getSteamAppId())
                        .launchUrl(item.getLaunchUrl())
                        .launchLabel(item.getLaunchLabel())
                        .connectCommand(item.getConnectCommand())
                        .connectHint(item.getConnectHint())
                        .onlinePlayers(item.getOnlinePlayers())
                        .maxPlayers(item.getMaxPlayers())
                        .build())
                .collect(Collectors.toList());
    }

    @Override
    public ServerBrowserItemVO updateConnectionOverride(Long instanceId, String address, Integer port) {
        GameInstance instance = instanceMapper.selectById(instanceId);
        if (instance == null) {
            throw new BusinessException("实例不存在");
        }
        String cleanAddress = address == null ? "" : address.trim();
        if (!cleanAddress.isEmpty() && (!isSafeAddress(cleanAddress)
                || "0.0.0.0".equals(cleanAddress) || "::".equals(cleanAddress))) {
            throw new BusinessException("连接地址格式不正确，请填写有效的 IP 或域名（不要包含端口或协议）");
        }
        if (port != null && (port < 1 || port > 65535)) {
            throw new BusinessException("连接端口必须在 1-65535 之间");
        }
        if (cleanAddress.isEmpty() && port != null) {
            throw new BusinessException("设置连接端口时必须同时填写连接地址");
        }

        String storedAddress = cleanAddress(cleanAddress);
        Map<String, Object> config = instance.getConfigInfo() == null
                ? new HashMap<>() : new HashMap<>(instance.getConfigInfo());
        if (storedAddress == null) {
            config.remove("connectAddress");
            config.remove("connectPort");
        } else {
            config.put("connectAddress", storedAddress);
            if (port != null) config.put("connectPort", port);
            else config.remove("connectPort");
        }
        GameInstance update = new GameInstance();
        update.setId(instance.getId());
        update.setConfigInfo(config);
        instanceMapper.updateById(update);
        instance.setConfigInfo(config);

        GameMetadata game = instance.getGameId() != null
                ? gameMetadataMapper.selectById(instance.getGameId()) : null;
        if (game == null && instance.getGameCode() != null) {
            game = gameMetadataMapper.selectByGameCode(instance.getGameCode());
        }
        Host host = instance.getHostId() != null ? hostMapper.selectById(instance.getHostId()) : null;
        return toItem(instance, game, host, new HashMap<>());
    }

    private GameMetadata resolveGame(GameInstance instance, Map<Long, GameMetadata> byId,
                                     Map<String, GameMetadata> byCode) {
        GameMetadata game = instance.getGameId() == null ? null : byId.get(instance.getGameId());
        if (game == null && instance.getGameCode() != null) game = byCode.get(instance.getGameCode());
        return game;
    }

    private ServerBrowserItemVO toItem(GameInstance instance, GameMetadata game, Host host,
                                       Map<String, String> pluginIcons) {
        Map<String, Object> deployConfig = game != null && game.getDeployConfig() != null
                ? game.getDeployConfig() : Map.of();
        Map<String, Object> connection = deployConfig.get("connection") instanceof Map<?, ?> raw
                ? toStringKeyMap(raw) : Map.of();

        Map<String, Object> configInfo = instance.getConfigInfo() == null
                ? Map.of() : instance.getConfigInfo();
        Map<String, Object> portConfig = instance.getPortConfig() == null
                ? Map.of() : instance.getPortConfig();

        String fallbackHost = host != null ? host.getIpAddress() : null;
        String configuredAddress = firstValidAddress(configInfo, addressKeys(connection));
        String rawAddress = configuredAddress != null ? configuredAddress : fallbackHost;
        String address = cleanAddress(rawAddress);
        Integer port = resolvePort(configInfo, portConfig, game, connection);
        String endpoint = address != null && port != null ? formatEndpoint(address, port) : null;

        String type = stringValue(connection.get("type"));
        Long steamAppId = toLong(connection.get("steamAppId"));
        if (type == null || type.isBlank()) type = steamAppId != null ? "steam" : "copy";
        type = type.toLowerCase(Locale.ROOT).trim();
        if (!List.of("steam", "protocol", "copy").contains(type)) type = "copy";

        String launchUrl = null;
        String launchLabel = null;
        String connectCommand = renderTemplate(stringValue(connection.get("commandTemplate")), address, port, endpoint);
        if ("steam".equals(type)) {
            String template = stringValue(connection.get("launchTemplate"));
            if (template == null) template = "steam://connect/{endpoint}";
            launchUrl = renderTemplate(template, address, port, endpoint);
            if (!isSafeLaunchUrl(launchUrl, "steam")) launchUrl = null;
            if (connectCommand == null && endpoint != null) connectCommand = "connect " + endpoint;
            launchLabel = firstNonBlank(stringValue(connection.get("launchLabel")), "Steam 连接");
        } else if ("protocol".equals(type)) {
            launchUrl = renderTemplate(stringValue(connection.get("launchTemplate")), address, port, endpoint);
            if (!isSafeLaunchUrl(launchUrl, null)) launchUrl = null;
            launchLabel = firstNonBlank(stringValue(connection.get("launchLabel")), "打开客户端");
        }

        InstanceStatus status = instance.getRunStatus() == null
                ? null : InstanceStatus.fromCode(instance.getRunStatus());
        boolean running = status == InstanceStatus.RUNNING;
        boolean connectable = running && endpoint != null;
        String unavailableReason = null;
        if (!running) unavailableReason = status != null ? "实例当前" + status.getDescription() : "实例状态未知";
        else if (endpoint == null) unavailableReason = "未获取到有效的连接地址或端口";

        String gameCode = instance.getGameCode() != null ? instance.getGameCode()
                : game != null ? game.getGameCode() : null;
        String iconUrl = game != null ? game.getIconUrl() : null;
        if (gameCode != null) {
            String pluginIcon = pluginIcons.computeIfAbsent(gameCode,
                    code -> Objects.toString(pluginFrameworkService.getPluginIconUrl(code), ""));
            if (!pluginIcon.isBlank()) iconUrl = pluginIcon;
        }

        String defaultHint = switch (type) {
            case "steam" -> "点击后通过 Steam 连接；也可复制连接命令在游戏控制台粘贴执行。";
            case "protocol" -> launchUrl != null ? "点击将尝试唤起本机游戏客户端协议，也可复制连接命令。" : "该游戏暂不支持一键唤起，请复制连接信息。";
            default -> "复制服务器地址后，在游戏的多人游戏 / 直接连接入口粘贴。";
        };

        return ServerBrowserItemVO.builder()
                .instanceId(instance.getId())
                .instanceName(instance.getInstanceName())
                .remark(instance.getRemark())
                .gameId(game != null ? game.getId() : instance.getGameId())
                .gameCode(gameCode)
                .gameName(game != null ? game.getGameName() : gameCode)
                .description(game != null ? game.getDescription() : null)
                .iconUrl(iconUrl)
                .deployType(instance.getDeployType())
                .status(status != null ? status.getWireKey() : "unknown")
                .statusText(status != null ? status.getDescription() : "未知")
                .connectable(connectable)
                .unavailableReason(unavailableReason)
                .hostId(instance.getHostId())
                .hostName(host != null ? host.getHostName() : null)
                .hostIp(host != null ? host.getIpAddress() : null)
                .address(address)
                .port(port)
                .endpoint(endpoint)
                .connectionType(type)
                .steamAppId(steamAppId)
                .launchUrl(launchUrl)
                .launchLabel(launchUrl != null ? launchLabel : null)
                .connectCommand(connectCommand)
                .connectHint(buildHint(connection, address, type, defaultHint))
                .configuredConnectAddress(stringValue(configInfo.get("connectAddress")))
                .onlinePlayers(running ? instance.getOnlinePlayers() : 0)
                .maxPlayers(firstPositiveInt(configInfo, DEFAULT_MAX_PLAYER_KEYS))
                .updateTime(instance.getUpdateTime())
                .build();
    }

    private boolean matchesKeyword(ServerBrowserItemVO item, String keyword) {
        return contains(item.getInstanceName(), keyword) || contains(item.getGameName(), keyword)
                || contains(item.getGameCode(), keyword) || contains(item.getHostName(), keyword)
                || contains(item.getEndpoint(), keyword) || contains(item.getRemark(), keyword);
    }

    private boolean contains(String value, String lowerKeyword) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(lowerKeyword);
    }

    private String firstValidAddress(Map<String, Object> configInfo, List<String> keys) {
        for (String key : keys) {
            String value = cleanAddress(stringValue(configInfo.get(key)));
            if (value == null) continue;
            if (!"connectAddress".equals(key)
                    && ("127.0.0.1".equals(value) || "localhost".equalsIgnoreCase(value))) continue;
            return value;
        }
        return null;
    }

    private List<String> addressKeys(Map<String, Object> connection) {
        List<String> configured = new ArrayList<>();
        configured.add("connectAddress");
        String single = stringValue(connection.get("addressConfigKey"));
        if (single != null && !single.isBlank() && !configured.contains(single)) configured.add(single);
        for (String key : stringList(connection.get("addressConfigKeys"))) {
            if (!configured.contains(key)) configured.add(key);
        }
        for (String key : DEFAULT_ADDRESS_KEYS) {
            if (!configured.contains(key)) configured.add(key);
        }
        return configured;
    }

    private String cleanAddress(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        if (trimmed.startsWith("[") && trimmed.endsWith("]")) trimmed = trimmed.substring(1, trimmed.length() - 1);
        if (trimmed.isEmpty() || "0.0.0.0".equals(trimmed) || "::".equals(trimmed) || !isSafeAddress(trimmed)) return null;
        return trimmed;
    }

    private boolean isSafeAddress(String value) {
        if (value == null || value.length() > 253) return false;
        if (value.startsWith("[") && value.endsWith("]") && value.indexOf('[') == 0
                && value.indexOf(']') == value.length() - 1) {
            value = value.substring(1, value.length() - 1);
        }
        if (value.contains("[") || value.contains("]")) return false;
        long colons = value.chars().filter(c -> c == ':').count();
        if (colons == 1) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean ok = Character.isLetterOrDigit(c) || c == '.' || c == '-' || c == ':';
            if (!ok) return false;
        }
        return !value.isEmpty();
    }

    private Integer resolvePort(Map<String, Object> configInfo, Map<String, Object> portConfig,
                                GameMetadata game, Map<String, Object> connection) {
        Integer override = positivePort(configInfo.get("connectPort"));
        if (override != null) return override;
        String preferredPortKey = stringValue(connection.get("portConfigKey"));
        List<String> portKeys = preferredPortKey == null || preferredPortKey.isBlank()
                ? List.of("game", "gamePort", "port")
                : List.of(preferredPortKey, "game", "gamePort", "port");
        for (String key : portKeys) {
            Integer value = positivePort(portConfig.get(key));
            if (value != null) return value;
        }
        String infoPortKey = stringValue(connection.get("portConfigInfoKey"));
        List<String> infoKeys = infoPortKey == null || infoPortKey.isBlank()
                ? List.of("GAME_PORT", "port", "gamePort", "serverPort")
                : List.of(infoPortKey, "GAME_PORT", "port", "gamePort", "serverPort");
        for (String key : infoKeys) {
            Integer value = positivePort(configInfo.get(key));
            if (value != null) return value;
        }
        return game != null ? positivePort(game.getDefaultPort()) : null;
    }

    private String buildHint(Map<String, Object> connection, String address, String type, String defaultHint) {
        String hint = firstNonBlank(stringValue(connection.get("hint")), defaultHint);
        if (isPrivateIpv4(address)) {
            hint += " 当前为内网地址，公网玩家可点击「连接设置」填写公网域名或 IP。";
        }
        return hint;
    }

    private boolean isPrivateIpv4(String address) {
        if (address == null || address.contains(":")) return false;
        if (address.startsWith("10.") || address.startsWith("192.168.")) return true;
        if (!address.startsWith("172.")) return false;
        String rest = address.substring(4);
        int dot = rest.indexOf('.');
        try {
            int second = Integer.parseInt(dot > 0 ? rest.substring(0, dot) : rest);
            return second >= 16 && second <= 31;
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    private Integer positivePort(Object value) {
        Integer number = toInteger(value);
        return number != null && number >= 1 && number <= 65535 ? number : null;
    }

    private Integer firstPositiveInt(Map<String, Object> map, List<String> keys) {
        for (String key : keys) {
            Integer value = toInteger(map.get(key));
            if (value != null && value >= 0) return value;
        }
        return null;
    }

    private Integer toInteger(Object value) {
        if (value instanceof Number number) return number.intValue();
        if (value instanceof String str) {
            try { return Integer.parseInt(str.trim()); } catch (NumberFormatException ignored) { return null; }
        }
        return null;
    }

    private Long toLong(Object value) {
        Integer integer = toInteger(value);
        return integer != null ? integer.longValue() : null;
    }

    private String formatEndpoint(String address, int port) {
        String host = address.contains(":") && !address.startsWith("[") ? "[" + address + "]" : address;
        return host + ":" + port;
    }

    private String renderTemplate(String template, String address, Integer port, String endpoint) {
        if (template == null || template.isBlank() || template.indexOf('\n') >= 0 || template.indexOf('\r') >= 0) return null;
        if (endpoint == null) return null;
        return template.replace("{endpoint}", endpoint)
                .replace("{host}", address)
                .replace("{address}", address)
                .replace("{port}", String.valueOf(port));
    }

    private boolean isSafeLaunchUrl(String url, String requiredScheme) {
        if (url == null || url.isBlank() || url.chars().anyMatch(c -> c <= 32 || c == 127)) return false;
        int colon = url.indexOf(':');
        if (colon <= 0) return false;
        String scheme = url.substring(0, colon).toLowerCase(Locale.ROOT);
        if (!scheme.matches("[a-z][a-z0-9+.-]*") || FORBIDDEN_SCHEMES.contains(scheme)) return false;
        return requiredScheme == null || requiredScheme.equals(scheme);
    }

    private String stringValue(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private String firstNonBlank(String first, String fallback) {
        return first != null && !first.isBlank() ? first : fallback;
    }

    private List<String> stringList(Object value) {
        if (!(value instanceof List<?> list)) return List.of();
        return list.stream().map(this::stringValue).filter(Objects::nonNull).collect(Collectors.toList());
    }

    private Map<String, Object> toStringKeyMap(Map<?, ?> raw) {
        Map<String, Object> result = new LinkedHashMap<>();
        raw.forEach((key, value) -> { if (key != null) result.put(String.valueOf(key), value); });
        return result;
    }
}
