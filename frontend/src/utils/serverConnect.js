import {
  hostPluginIconUrl,
  runtimeJarPluginIconUrl,
} from "@/utils/pluginIcons";

const SAFE_PROTOCOLS = new Set([
  "steam:",
  "fivem:",
  "minecraft:",
  "minecraftv1:",
]);

/**
 * 只允许非脚本、非网页导航的本机协议链接。Steam 页面链接 http/https 不在此放行。
 */
export function isSafeLaunchUrl(url) {
  if (typeof url !== "string" || !url.trim() || /\s/.test(url)) return false;
  if (
    Array.from(url.trim()).some(
      (ch) => ch.charCodeAt(0) <= 31 || ch.charCodeAt(0) === 127,
    )
  )
    return false;
  const colon = url.indexOf(":");
  if (colon <= 0) return false;
  const scheme = url.slice(0, colon + 1).toLowerCase();
  if (SAFE_PROTOCOLS.has(scheme)) return true;
  return (
    /^[a-z][a-z0-9+.-]*:$/.test(scheme) &&
    !["javascript:", "data:", "vbscript:", "file:", "http:", "https:"].includes(
      scheme,
    )
  );
}

export function iconCandidates(server = {}) {
  const candidates = [
    hostPluginIconUrl(server.gameCode),
    server.iconUrl,
    runtimeJarPluginIconUrl(server.gameCode),
  ];
  return [
    ...new Set(
      candidates.filter((value) => typeof value === "string" && value.trim()),
    ),
  ];
}

export function connectionTypeLabel(type) {
  switch (type) {
    case "steam":
      return "Steam";
    case "protocol":
      return "客户端协议";
    default:
      return "地址连接";
  }
}

export function formatPlayerCount(server = {}) {
  if (server.status !== "running") return "—";
  const online = Number.isFinite(Number(server.onlinePlayers))
    ? Number(server.onlinePlayers)
    : null;
  if (online === null) return "—";
  if (
    server.maxPlayers !== null &&
    server.maxPlayers !== undefined &&
    Number.isFinite(Number(server.maxPlayers))
  ) {
    return `${online} / ${Number(server.maxPlayers)}`;
  }
  return String(online);
}

export function fallbackDescription(server = {}) {
  if (server.description) return server.description;
  const game = server.gameName || server.gameCode || "该游戏";
  return `${game} 专属联机服务器，部署在 ${server.hostName || "平台主机"}，可通过下方连接信息加入。`;
}
