package com.gameplatform.controller;

import com.gameplatform.common.result.Result;
import com.gameplatform.service.ServerBrowserService;
import com.gameplatform.vo.PublicServerLobbyItemVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "公开服务器列表", description = "独立于管理后台的公开只读服务器大厅")
@RestController
@RequestMapping("/server-lobby")
@RequiredArgsConstructor
public class ServerLobbyController {

    private final ServerBrowserService serverBrowserService;

    @Operation(summary = "获取公开在线服务器卡片列表（免登录）")
    @GetMapping
    public Result<List<PublicServerLobbyItemVO>> list() {
        return Result.success(serverBrowserService.listPublicLobby());
    }
}
