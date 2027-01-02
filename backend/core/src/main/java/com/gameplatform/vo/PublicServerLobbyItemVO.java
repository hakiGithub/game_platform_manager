package com.gameplatform.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;

/**
 * 公开服务器大厅白名单投影：仅面向匿名玩家的只读连接字段。
 * 不含 hostIp（SSH 地址）、hostId、备注原文或任何 configInfo 内部字段。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "公开服务器列表卡片")
public class PublicServerLobbyItemVO implements Serializable {
    private static final long serialVersionUID = 1L;

    private Long instanceId;
    private String instanceName;
    private String gameCode;
    private String gameName;
    private String description;
    private String iconUrl;
    private String hostName;
    private String status;
    private String statusText;

    private String address;
    private Integer port;
    private String endpoint;
    private String connectionType;
    private Long steamAppId;
    private String launchUrl;
    private String launchLabel;
    private String connectCommand;
    private String connectHint;
    private Integer onlinePlayers;
    private Integer maxPlayers;
}
