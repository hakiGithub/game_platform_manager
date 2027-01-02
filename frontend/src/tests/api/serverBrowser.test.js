import { beforeEach, describe, expect, it, vi } from "vitest";

vi.mock("@/utils/request", () => ({ default: vi.fn() }));

describe("serverBrowser API", () => {
  let request;
  let api;

  beforeEach(async () => {
    vi.clearAllMocks();
    request = (await import("@/utils/request")).default;
    api = await import("@/api/serverBrowser");
  });

  it("queries the server browser endpoint", async () => {
    request.mockResolvedValue([{ instanceId: 1 }]);
    const result = await api.getServerBrowserList({ connectableOnly: true });
    expect(request).toHaveBeenCalledWith({
      url: "/server-browser",
      method: "get",
      params: { connectableOnly: true },
    });
    expect(result).toEqual([{ instanceId: 1 }]);
  });

  it("updates only the player connection override", async () => {
    request.mockResolvedValue({ instanceId: 7 });
    await api.updateServerConnection(7, {
      address: "play.example.com",
      port: 27016,
    });
    expect(request).toHaveBeenCalledWith({
      url: "/server-browser/7/connection",
      method: "put",
      data: { address: "play.example.com", port: 27016 },
    });
  });
});
