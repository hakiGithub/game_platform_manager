import { beforeEach, describe, expect, it, vi } from "vitest";

vi.mock("@/utils/request", () => ({ default: vi.fn() }));

describe("pluginStore API", () => {
  let request;
  let api;

  beforeEach(async () => {
    vi.clearAllMocks();
    request = (await import("@/utils/request")).default;
    api = await import("@/api/pluginStore");
    request.mockResolvedValue({});
  });

  it("读取接口包括安装计划，均使用 GET 与静默错误处理", async () => {
    await api.getPluginStoreSources();
    expect(request).toHaveBeenLastCalledWith({
      url: "/plugin-store/sources",
      method: "get",
      silent: true,
    });
    await api.getPluginStoreAssets("s 1");
    expect(request).toHaveBeenLastCalledWith({
      url: "/plugin-store/sources/s 1/assets",
      method: "get",
      silent: true,
    });
    await api.getInstalledPluginStorePackages();
    expect(request).toHaveBeenLastCalledWith({
      url: "/plugin-store/installed",
      method: "get",
      silent: true,
    });
    await api.getPluginStoreInstallPlan("a 1");
    expect(request).toHaveBeenLastCalledWith({
      url: "/plugin-store/assets/a 1/install-plan",
      method: "get",
      silent: true,
    });
    await api.getPluginStoreOperation("op-1");
    expect(request).toHaveBeenLastCalledWith({
      url: "/plugin-store/operations/op-1",
      method: "get",
      silent: true,
    });
    await api.getActivePluginStoreOperations();
    expect(request).toHaveBeenLastCalledWith({
      url: "/plugin-store/operations/active",
      method: "get",
      silent: true,
    });
  });

  it("源的写接口传递正确方法与请求体", async () => {
    await api.createPluginStoreSource({
      repoUrl: "https://github.com/acme/demo",
      token: "secret",
    });
    expect(request).toHaveBeenLastCalledWith({
      url: "/plugin-store/sources",
      method: "post",
      data: { repoUrl: "https://github.com/acme/demo", token: "secret" },
      silent: true,
    });
    await api.updatePluginStoreSource("s1", { name: "Demo", clearToken: true });
    expect(request).toHaveBeenLastCalledWith({
      url: "/plugin-store/sources/s1",
      method: "put",
      data: { name: "Demo", clearToken: true },
      silent: true,
    });
    await api.refreshPluginStoreSource("s1");
    expect(request).toHaveBeenLastCalledWith({
      url: "/plugin-store/sources/s1/refresh",
      method: "post",
      silent: true,
    });
    await api.disablePluginStoreSource("s1");
    expect(request).toHaveBeenLastCalledWith({
      url: "/plugin-store/sources/s1/disable",
      method: "post",
      silent: true,
    });
    await api.enablePluginStoreSource("s1");
    expect(request).toHaveBeenLastCalledWith({
      url: "/plugin-store/sources/s1/enable",
      method: "post",
      silent: true,
    });
    await api.deletePluginStoreSource("s1");
    expect(request).toHaveBeenLastCalledWith({
      url: "/plugin-store/sources/s1",
      method: "delete",
      silent: true,
    });
  });

  it("安装通过请求体携带确认标志与指纹，不存在任务内确认或取消接口", async () => {
    await api.installPluginStoreAsset("a1", {
      confirmReplace: true,
      confirmationFingerprint: "fingerprint-1",
    });
    expect(request).toHaveBeenLastCalledWith({
      url: "/plugin-store/assets/a1/install",
      method: "post",
      data: { confirmReplace: true, confirmationFingerprint: "fingerprint-1" },
      silent: true,
    });
    await api.uninstallPluginStorePackage("plugin-demo");
    expect(request).toHaveBeenLastCalledWith({
      url: "/plugin-store/installed/plugin-demo/uninstall",
      method: "post",
      silent: true,
    });
    expect(api.confirmPluginStoreOperation).toBeUndefined();
    expect(api.cancelPluginStoreOperation).toBeUndefined();
  });
});
