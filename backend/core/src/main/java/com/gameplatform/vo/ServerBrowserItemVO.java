package com.gameplatform.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 服务器大厅卡片视图。刻意不携带 configInfo / portConfig 原文，避免泄露 RCON 或游戏密码。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "服务器大厅卡片")
public class ServerBrowserItemVO implements Serializable {
    private static final long serialVersionUID = 1L;

    private Long instanceId;
    private String instanceName;
    private String remark;
    private Long gameId;
    private String gameCode;
    private String gameName;
    private String description;
    private String iconUrl;
    private String deployType;

    private String status;
    private String statusText;
    private Boolean connectable;
    private String unavailableReason;

    private Long hostId;
    private String hostName;
    private String hostIp;
    private String address;
    private Integer port;
    private String endpoint;

    @Schema(description = "连接类型：steam / protocol / copy")
    private String connectionType;
    private Long steamAppId;
    private String launchUrl;
    private String launchLabel;
    private String connectCommand;
    private String connectHint;
    private String configuredConnectAddress;

    private Integer onlinePlayers;
    private Integer maxPlayers;
    private LocalDateTime updateTime;
}
