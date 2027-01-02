package com.gameplatform.service;

import com.gameplatform.vo.ServerBrowserItemVO;

import java.util.List;

public interface ServerBrowserService {

    /**
     * 查询已部署实例（排除未安装记录），运行中且具备有效地址端口的实例排在前面。
     */
    List<ServerBrowserItemVO> listServers(String keyword, String gameCode, Boolean connectableOnly);

    /**
     * 仅更新玩家连接地址覆盖（configInfo.connectAddress / connectPort），不影响 SSH 地址或其它配置。
     * 地址留空且端口为空时清除覆盖。
     */
    ServerBrowserItemVO updateConnectionOverride(Long instanceId, String address, Integer port);
}
