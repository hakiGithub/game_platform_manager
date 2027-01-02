import request from "@/utils/request";

/**
 * 服务器大厅 API（后端只返回白名单连接字段，不返回完整 configInfo）。
 */
export function getServerBrowserList(params) {
  return request({
    url: "/server-browser",
    method: "get",
    params,
  });
}

/**
 * 设置或清除玩家侧连接地址覆盖。
 * @param {number|string} instanceId
 * @param {{address?: string|null, port?: number|null}} data
 */
export function updateServerConnection(instanceId, data) {
  return request({
    url: `/server-browser/${instanceId}/connection`,
    method: "put",
    data,
  });
}
