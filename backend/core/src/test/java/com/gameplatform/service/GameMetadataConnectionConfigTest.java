package com.gameplatform.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gameplatform.config.GameYamlConfig;
import com.gameplatform.entity.GameMetadata;
import com.gameplatform.mapper.GameMetadataMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class GameMetadataConnectionConfigTest {

    @TempDir
    Path tempDir;

    @Test
    void connectionYamlParsesStoresAndReloadsThroughExternalScanner() throws Exception {
        GameMetadataMapper mapper = mock(GameMetadataMapper.class);
        ObjectMapper objectMapper = new ObjectMapper();
        GameMetadataScanner scanner = new GameMetadataScanner(mapper, objectMapper);
        String yaml = """
                game:
                  code: demo
                  name: Demo Game
                  defaultPorts:
                    game: 27015
                  connection:
                    type: steam
                    steamAppId: 550
                    commandTemplate: connect {endpoint}
                    addressConfigKey: PUBLIC_IP
                    portConfigInfoKey: GAME_PORT
                    addressConfigKeys:
                      - publicAddress
                    hint: 使用 Steam 加入
                """;

        GameYamlConfig config = scanner.parseYamlString(yaml);
        assertNotNull(config);
        assertEquals(Long.valueOf(550), config.getGame().getConnection().getSteamAppId());
        assertEquals("PUBLIC_IP", config.getGame().getConnection().getAddressConfigKey());
        assertEquals("GAME_PORT", config.getGame().getConnection().getPortConfigInfoKey());
        assertEquals(List.of("publicAddress"), config.getGame().getConnection().getAddressConfigKeys());
        Map<String, Object> deployConfig = scanner.buildDeployConfig(config);
        Map<?, ?> connection = (Map<?, ?>) deployConfig.get("connection");
        assertNotNull(connection);
        assertEquals("steam", connection.get("type"));
        assertEquals(550L, connection.get("steamAppId"));

        when(mapper.selectByGameCode("demo")).thenReturn(null);
        when(mapper.insert(any(GameMetadata.class))).thenAnswer(inv -> {
            GameMetadata value = inv.getArgument(0);
            value.setId(1L);
            return 1;
        });
        Files.writeString(tempDir.resolve("demo.yml"), yaml);
        var result = scanner.scanExternalDirectory(tempDir.toString());
        assertEquals(0, result.getErrorCount(), result.getErrors().toString());
        assertEquals(1, result.getSuccessCount());
        verify(mapper).insert(argThat(meta ->
                meta.getDeployConfig() != null && meta.getDeployConfig().get("connection") instanceof Map<?, ?> c
                        && Long.valueOf(550).equals(c.get("steamAppId"))
                        && "GAME_PORT".equals(c.get("portConfigInfoKey"))));
    }

    @Test
    void convertToYamlConfigPreservesConnectionSection() {
        GameMetadataMapper mapper = mock(GameMetadataMapper.class);
        GameMetadataScanner scanner = new GameMetadataScanner(mapper, new ObjectMapper());
        GameMetadata metadata = new GameMetadata();
        metadata.setGameCode("demo");
        metadata.setGameName("Demo Game");
        metadata.setDeployConfig(Map.of(
                "defaultPorts", Map.of("game", 27015),
                "connection", Map.of("type", "steam", "steamAppId", 550L)
        ));
        when(mapper.selectByGameCode("demo")).thenReturn(metadata);

        GameYamlConfig converted = org.springframework.test.util.ReflectionTestUtils
                .invokeMethod(scanner, "convertToYamlConfig", metadata);
        assertNotNull(converted);
        assertNotNull(converted.getGame().getConnection());
        assertEquals("steam", converted.getGame().getConnection().getType());
        assertEquals(Long.valueOf(550), converted.getGame().getConnection().getSteamAppId());
    }

    @Test
    void allBundledGameYamlFilesParseWithConnectionField() throws Exception {
        GameMetadataScanner scanner = new GameMetadataScanner(mock(GameMetadataMapper.class), new ObjectMapper());
        Path dir = Path.of("src", "main", "resources", "games");
        assertTrue(Files.isDirectory(dir), "测试工作目录应指向 backend/core");
        int parsed = 0;
        try (var stream = Files.list(dir)) {
            for (Path path : stream.filter(p -> p.toString().endsWith(".yml")).toList()) {
                GameYamlConfig config = scanner.parseYamlString(Files.readString(path));
                assertTrue(config.isValid(), path.toString());
                parsed++;
            }
        }
        assertTrue(parsed >= 150, "内置游戏元数据数量异常: " + parsed);
    }
}
