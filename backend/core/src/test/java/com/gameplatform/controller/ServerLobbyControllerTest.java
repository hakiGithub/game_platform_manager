package com.gameplatform.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gameplatform.service.ServerBrowserService;
import com.gameplatform.vo.PublicServerLobbyItemVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class ServerLobbyControllerTest {

    @Mock private ServerBrowserService service;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        ObjectMapper mapper = Jackson2ObjectMapperBuilder.json().build();
        mockMvc = MockMvcBuilders.standaloneSetup(new ServerLobbyController(service))
                .setMessageConverters(new MappingJackson2HttpMessageConverter(mapper))
                .build();
    }

    @Test
    void publicEndpointReturnsOnlyPublicWhitelistFields() throws Exception {
        PublicServerLobbyItemVO item = PublicServerLobbyItemVO.builder()
                .instanceId(1L).instanceName("周末战役服").gameCode("l4d2")
                .gameName("求生之路2").description("四人合作生存射击")
                .hostName("华东节点").status("running").statusText("在线")
                .address("play.example.com").port(27015).endpoint("play.example.com:27015")
                .connectionType("steam").launchUrl("steam://connect/play.example.com:27015")
                .connectCommand("connect play.example.com:27015")
                .onlinePlayers(5).maxPlayers(16).build();
        when(service.listPublicLobby()).thenReturn(List.of(item));

        mockMvc.perform(get("/server-lobby"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data[0].endpoint").value("play.example.com:27015"))
                .andExpect(jsonPath("$.data[0].statusText").value("在线"))
                .andExpect(jsonPath("$.data[0].launchUrl").value("steam://connect/play.example.com:27015"))
                .andExpect(jsonPath("$.data[0].hostIp").doesNotExist())
                .andExpect(jsonPath("$.data[0].hostId").doesNotExist())
                .andExpect(jsonPath("$.data[0].remark").doesNotExist())
                .andExpect(jsonPath("$.data[0].configuredConnectAddress").doesNotExist())
                .andExpect(jsonPath("$.data[0].configInfo").doesNotExist());
    }
}
