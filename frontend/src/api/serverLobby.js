const PUBLIC_API_BASE = (import.meta.env.VITE_API_BASE_URL || "/api").replace(
  /\/$/,
  "",
);

/**
 * 公开服务器大厅请求。
 * 刻意不走管理端 Axios 拦截器：不携带本地残留 Token、credentials=omit，
 * 也不会因 401 被全局拦截器重定向到管理后台登录页。
 */
export async function getPublicServerLobby() {
  const controller = new AbortController();
  const timeout = window.setTimeout(() => controller.abort(), 15_000);
  try {
    const response = await fetch(`${PUBLIC_API_BASE}/server-lobby`, {
      method: "GET",
      headers: { Accept: "application/json" },
      credentials: "omit",
      signal: controller.signal,
    });
    const body = await response.json().catch(() => null);
    if (!response.ok) {
      throw new Error(
        body?.message || `服务器列表加载失败（HTTP ${response.status}）`,
      );
    }
    if (body?.code === 200 || body?.code === 0) {
      return Array.isArray(body.data) ? body.data : [];
    }
    throw new Error(body?.message || "服务器列表响应格式异常");
  } finally {
    window.clearTimeout(timeout);
  }
}
