package com.gameplatform.controller;

import com.gameplatform.common.result.Result;
import com.gameplatform.service.ServerBrowserService;
import com.gameplatform.vo.ServerBrowserItemVO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "服务器大厅", description = "已部署游戏服务器连接目录")
@RestController
@RequestMapping("/server-browser")
@RequiredArgsConstructor
public class ServerBrowserController {

    private final ServerBrowserService serverBrowserService;

    @Operation(summary = "获取可连接服务器卡片列表")
    @GetMapping
    public Result<List<ServerBrowserItemVO>> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String gameCode,
            @RequestParam(required = false) Boolean connectableOnly) {
        return Result.success(serverBrowserService.listServers(keyword, gameCode, connectableOnly));
    }

    @Operation(summary = "设置玩家侧连接地址覆盖（不影响主机 SSH 地址）")
    @PutMapping("/{instanceId}/connection")
    public Result<ServerBrowserItemVO> updateConnection(@PathVariable Long instanceId,
                                                        @RequestBody ConnectionOverrideRequest request) {
        return Result.success(serverBrowserService.updateConnectionOverride(
                instanceId, request == null ? null : request.address(), request == null ? null : request.port()));
    }

    public record ConnectionOverrideRequest(String address, Integer port) {
    }
}
