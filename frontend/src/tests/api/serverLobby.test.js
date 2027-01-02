import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { getPublicServerLobby } from "@/api/serverLobby";

describe("serverLobby public API", () => {
  beforeEach(() => {
    vi.stubGlobal("fetch", vi.fn());
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("fetches anonymously without Authorization or cookies and unwraps data", async () => {
    fetch.mockResolvedValue({
      ok: true,
      status: 200,
      json: async () => ({ code: 200, data: [{ instanceId: 1 }] }),
    });
    const data = await getPublicServerLobby();
    expect(data).toEqual([{ instanceId: 1 }]);
    expect(fetch).toHaveBeenCalledTimes(1);
    const [url, options] = fetch.mock.calls[0];
    expect(url).toBe("/api/server-lobby");
    expect(options.method).toBe("GET");
    expect(options.credentials).toBe("omit");
    expect(options.headers).toEqual({ Accept: "application/json" });
    expect(options.headers.Authorization).toBeUndefined();
  });

  it("surfaces HTTP and business failures without redirecting", async () => {
    fetch.mockResolvedValueOnce({
      ok: false,
      status: 503,
      json: async () => ({ message: "目录暂不可用" }),
    });
    await expect(getPublicServerLobby()).rejects.toThrow("目录暂不可用");
    fetch.mockResolvedValueOnce({
      ok: true,
      status: 200,
      json: async () => ({ code: 500, message: "业务错误" }),
    });
    await expect(getPublicServerLobby()).rejects.toThrow("业务错误");
  });
});
