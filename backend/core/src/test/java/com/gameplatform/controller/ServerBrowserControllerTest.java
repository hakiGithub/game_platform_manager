package com.gameplatform.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gameplatform.service.ServerBrowserService;
import com.gameplatform.vo.ServerBrowserItemVO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class ServerBrowserControllerTest {

    @Mock private ServerBrowserService serverBrowserService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        ObjectMapper mapper = Jackson2ObjectMapperBuilder.json().build();
        mockMvc = MockMvcBuilders.standaloneSetup(new ServerBrowserController(serverBrowserService))
                .setMessageConverters(new MappingJackson2HttpMessageConverter(mapper))
                .build();
    }

    @Test
    void listReturnsSteamConnectionCardContract() throws Exception {
        ServerBrowserItemVO item = ServerBrowserItemVO.builder()
                .instanceId(12L)
                .instanceName("L4D2 战役服")
                .gameCode("l4d2")
                .gameName("求生之路2")
                .description("四人合作生存射击")
                .connectable(true)
                .address("play.example.com")
                .port(27015)
                .endpoint("play.example.com:27015")
                .connectionType("steam")
                .launchUrl("steam://connect/play.example.com:27015")
                .connectCommand("connect play.example.com:27015")
                .build();
        when(serverBrowserService.listServers("战役", "l4d2", true)).thenReturn(List.of(item));

        mockMvc.perform(get("/server-browser")
                        .param("keyword", "战役")
                        .param("gameCode", "l4d2")
                        .param("connectableOnly", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data[0].instanceId").value(12))
                .andExpect(jsonPath("$.data[0].launchUrl").value("steam://connect/play.example.com:27015"))
                .andExpect(jsonPath("$.data[0].description").value("四人合作生存射击"))
                .andExpect(jsonPath("$.data[0].configInfo").doesNotExist());
    }

    @Test
    void updateConnectionPassesAddressAndPortToService() throws Exception {
        ServerBrowserItemVO updated = ServerBrowserItemVO.builder()
                .instanceId(12L).endpoint("lobby.example.com:27020")
                .launchUrl("steam://connect/lobby.example.com:27020").build();
        when(serverBrowserService.updateConnectionOverride(12L, "lobby.example.com", 27020))
                .thenReturn(updated);

        mockMvc.perform(put("/server-browser/12/connection")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"address\":\"lobby.example.com\",\"port\":27020}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.endpoint").value("lobby.example.com:27020"));
        verify(serverBrowserService).updateConnectionOverride(12L, "lobby.example.com", 27020);
    }
}
