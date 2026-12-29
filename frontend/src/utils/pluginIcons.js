/**
 * 插件入口与插件商店卡片使用的宿主游戏图标。
 *
 * 9 个游戏插件统一使用宿主内置的 256×256 高清图标（见
 * `public/icons/plugins/README.md`）。插件 JAR 自带的 `ui/assets/icon.png`
 * 多数只有 32×32（或为白底 logo），直接展示会模糊、风格不统一，因此宿主
 * 图标优先；未收录的 gameCode 仍回退到插件运行时的图标接口。
 */
export const HOST_PLUGIN_ICONS = Object.freeze({
  l4d2: "/icons/plugins/l4d2.png",
  dst: "/icons/plugins/dst.png",
  dnf_tw: "/icons/plugins/dnf_tw.png",
  sdtd: "/icons/plugins/sdtd.png",
  stardew: "/icons/plugins/stardew.png",
  minecraft: "/icons/plugins/minecraft.png",
  freekill: "/icons/plugins/freekill.png",
  fivem: "/icons/plugins/fivem.png",
  dn: "/icons/plugins/dn.png",
});

/**
 * @param {string} gameCode 运行时插件清单中的 gameCode
 * @returns {string} 宿主内置图标地址；没有对应图标时返回空字符串
 */
export function hostPluginIconUrl(gameCode) {
  if (!gameCode) return "";
  return HOST_PLUGIN_ICONS[gameCode] || "";
}

/**
 * 插件运行时图标地址（JAR 自带的 `ui/assets/icon.png`）。
 * @param {string} gameCode
 * @returns {string}
 */
export function runtimeJarPluginIconUrl(gameCode) {
  if (!gameCode) return "";
  return `/api/pf4j/plugin/${encodeURIComponent(gameCode)}/ui/assets/icon.png`;
}

/**
 * 单个插件图标的展示地址：优先宿主高清图标，未收录时使用运行时图标。
 * @param {string} gameCode
 * @returns {string} 没有 gameCode 时返回空字符串（由调用方回退占位图标）
 */
export function runtimePluginIconUrl(gameCode) {
  if (!gameCode) return "";
  return hostPluginIconUrl(gameCode) || runtimeJarPluginIconUrl(gameCode);
}

/**
 * 按优先级排列的图标候选地址，供 <img> 加载失败时逐级回退。
 * @param {string} gameCode
 * @returns {string[]}
 */
export function runtimePluginIconCandidates(gameCode) {
  if (!gameCode) return [];
  const candidates = [];
  const hostIcon = hostPluginIconUrl(gameCode);
  if (hostIcon) candidates.push(hostIcon);
  candidates.push(runtimeJarPluginIconUrl(gameCode));
  return candidates;
}
