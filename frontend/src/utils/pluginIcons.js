/**
 * 插件图标的宿主兜底与运行时图标地址。
 *
 * 侧边栏优先使用插件自己的 `manifest.icon`；插件商店卡片只持有运行时插件列表
 * （含 `gameCode`），因此按 `gameCode` 解析图标：宿主内置图标优先兜底，
 * 其余使用插件 JAR 自带的 `ui/assets/icon.png`。
 */
export const HOST_PLUGIN_ICON_FALLBACKS = Object.freeze({
  l4d2: "/icons/plugins/l4d2.png",
  stardew: "/icons/plugins/stardew.png",
});

/**
 * @param {string} gameCode 运行时插件清单中的 gameCode
 * @returns {string} 图标地址；没有 gameCode 时返回空字符串（由调用方回退占位图标）
 */
export function runtimePluginIconUrl(gameCode) {
  if (!gameCode) return "";
  return (
    HOST_PLUGIN_ICON_FALLBACKS[gameCode] ||
    `/api/pf4j/plugin/${encodeURIComponent(gameCode)}/ui/assets/icon.png`
  );
}
