import request from "@/utils/request";

/**
 * 平台插件商店 API（ADR-0038）。写接口由后端强制管理员；前端隐藏按钮只是体验优化。
 */

export function getPluginStoreSources() {
  return request({ url: "/plugin-store/sources", method: "get", silent: true });
}

export function getPluginStoreAssets(sourceId) {
  return request({
    url: `/plugin-store/sources/${sourceId}/assets`,
    method: "get",
    silent: true,
  });
}

export function getInstalledPluginStorePackages() {
  return request({
    url: "/plugin-store/installed",
    method: "get",
    silent: true,
  });
}

export function createPluginStoreSource(data) {
  return request({
    url: "/plugin-store/sources",
    method: "post",
    data,
    silent: true,
  });
}

export function updatePluginStoreSource(id, data) {
  return request({
    url: `/plugin-store/sources/${id}`,
    method: "put",
    data,
    silent: true,
  });
}

export function refreshPluginStoreSource(id) {
  return request({
    url: `/plugin-store/sources/${id}/refresh`,
    method: "post",
    silent: true,
  });
}

export function disablePluginStoreSource(id) {
  return request({
    url: `/plugin-store/sources/${id}/disable`,
    method: "post",
    silent: true,
  });
}

export function enablePluginStoreSource(id) {
  return request({
    url: `/plugin-store/sources/${id}/enable`,
    method: "post",
    silent: true,
  });
}

export function deletePluginStoreSource(id) {
  return request({
    url: `/plugin-store/sources/${id}`,
    method: "delete",
    silent: true,
  });
}

export function installPluginStoreAsset(assetId) {
  return request({
    url: `/plugin-store/assets/${assetId}/install`,
    method: "post",
    silent: true,
  });
}

export function getPluginStoreOperation(id) {
  return request({
    url: `/plugin-store/operations/${id}`,
    method: "get",
    silent: true,
  });
}

export function getActivePluginStoreOperations() {
  return request({
    url: "/plugin-store/operations/active",
    method: "get",
    silent: true,
  });
}

export function confirmPluginStoreOperation(id) {
  return request({
    url: `/plugin-store/operations/${id}/confirm`,
    method: "post",
    silent: true,
  });
}

export function cancelPluginStoreOperation(id) {
  return request({
    url: `/plugin-store/operations/${id}/cancel`,
    method: "post",
    silent: true,
  });
}

export function uninstallPluginStorePackage(pluginId) {
  return request({
    url: `/plugin-store/installed/${pluginId}/uninstall`,
    method: "post",
    silent: true,
  });
}
