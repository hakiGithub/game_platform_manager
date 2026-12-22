/**
 * cloud.js API 单元测试
 * 起始目录浏览/应用均按账号内路径寻址，ID 只作为目录元数据。
 */

import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";

vi.mock("@/utils/request", () => ({
  default: vi.fn(),
}));

describe("cloud API", () => {
  let request;
  let cloudApi;

  beforeEach(async () => {
    vi.clearAllMocks();
    request = (await import("@/utils/request")).default;
    cloudApi = await import("@/api/cloud");
  });

  afterEach(() => {
    vi.clearAllMocks();
  });

  describe("listAccountFolders - 浏览账号目录", () => {
    it("uses the requested path and returns id/path metadata without substituting id for value", async () => {
      const mockResponse = {
        path: "/maps",
        rootField: "rootFolderId",
        idBased: true,
        folders: [
          {
            id: "-11",
            path: "/maps/coop",
            value: "/maps/coop",
            name: "coop",
          },
        ],
      };
      request.mockResolvedValue(mockResponse);

      const result = await cloudApi.listAccountFolders("live-189", "/maps");

      expect(request).toHaveBeenCalledWith({
        url: "/cloud/accounts/live-189/folders",
        method: "get",
        params: { path: "/maps" },
      });
      expect(result.folders[0]).toEqual(
        expect.objectContaining({
          id: "-11",
          path: "/maps/coop",
          value: "/maps/coop",
        }),
      );
    });

    it("defaults browsing to the account root path", async () => {
      request.mockResolvedValue({ path: "/", rootField: "rootFolderId", idBased: true, folders: [] });

      await cloudApi.listAccountFolders("live-189");

      expect(request).toHaveBeenCalledWith({
        url: "/cloud/accounts/live-189/folders",
        method: "get",
        params: { path: "/" },
      });
    });
  });

  describe("setAccountRootDir - 应用起始目录", () => {
    it("submits a path value for the backend to resolve provider semantics", async () => {
      request.mockResolvedValue({ name: "live-189", status: "HEALTHY" });

      await cloudApi.setAccountRootDir("live-189", "/maps/coop");

      expect(request).toHaveBeenCalledWith({
        url: "/cloud/accounts/live-189/root-dir",
        method: "post",
        data: { value: "/maps/coop" },
      });
    });
  });

  describe("OpenList 聚合实例 API", () => {
    it("lists aggregators without sending credentials", async () => {
      request.mockResolvedValue([{ id: "agg-1", name: "local-openlist", type: "openlist" }]);

      const rows = await cloudApi.listCloudAggregators();

      expect(request).toHaveBeenCalledWith({ url: "/cloud/aggregators", method: "get" });
      expect(rows[0].name).toBe("local-openlist");
    });

    it("creates and updates aggregator connection", async () => {
      request.mockResolvedValue({ id: "agg-1" });
      const payload = {
        name: "local-openlist",
        type: "openlist",
        baseUrl: "http://127.0.0.1:5244",
        username: "admin",
        password: "secret",
      };

      await cloudApi.createCloudAggregator(payload);
      expect(request).toHaveBeenCalledWith({
        url: "/cloud/aggregators",
        method: "post",
        data: payload,
      });

      await cloudApi.updateCloudAggregatorConnection("agg-1", {
        baseUrl: "http://127.0.0.1:5245",
        username: "admin",
        password: "new-secret",
      });
      expect(request).toHaveBeenLastCalledWith({
        url: "/cloud/aggregators/agg-1/connection",
        method: "put",
        data: {
          baseUrl: "http://127.0.0.1:5245",
          username: "admin",
          password: "new-secret",
        },
      });
    });

    it("syncs with dryRun/mountPrefix query and updates sync cron", async () => {
      request.mockResolvedValue({ scanned: 1, results: [] });

      await cloudApi.syncCloudAggregator("agg-1", { dryRun: true, mountPrefix: "/cloud" });
      expect(request).toHaveBeenCalledWith({
        url: "/cloud/aggregators/agg-1/sync",
        method: "post",
        params: { dryRun: true, mountPrefix: "/cloud" },
      });

      await cloudApi.updateCloudAggregatorSyncCron("agg-1", "*/30 * * * *");
      expect(request).toHaveBeenLastCalledWith({
        url: "/cloud/aggregators/agg-1/sync-cron",
        method: "put",
        data: { syncCron: "*/30 * * * *" },
      });

      await cloudApi.deleteCloudAggregator("agg-1");
      expect(request).toHaveBeenLastCalledWith({
        url: "/cloud/aggregators/agg-1",
        method: "delete",
      });
    });
  });
});
