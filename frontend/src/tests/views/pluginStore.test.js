import { beforeEach, describe, expect, it, vi } from "vitest";
import { flushPromises, mount } from "@vue/test-utils";
import { nextTick } from "vue";
import { createPinia, setActivePinia } from "pinia";
import ElementPlus from "element-plus";
import * as ElementPlusIcons from "@element-plus/icons-vue";
import PluginStoreView from "@/views/pluginStore/index.vue";
import { useUserStore } from "@/stores/user";
import * as api from "@/api/pluginStore";

const element = vi.hoisted(() => ({
  messages: {
    success: vi.fn(),
    warning: vi.fn(),
    error: vi.fn(),
    info: vi.fn(),
  },
  confirm: vi.fn(),
}));
const routerPush = vi.hoisted(() => vi.fn());

vi.mock("@/api/pluginStore", () => ({
  getPluginStoreSources: vi.fn(),
  getPluginStoreAssets: vi.fn(),
  getInstalledPluginStorePackages: vi.fn(),
  createPluginStoreSource: vi.fn(),
  updatePluginStoreSource: vi.fn(),
  refreshPluginStoreSource: vi.fn(),
  disablePluginStoreSource: vi.fn(),
  enablePluginStoreSource: vi.fn(),
  deletePluginStoreSource: vi.fn(),
  installPluginStoreAsset: vi.fn(),
  getPluginStoreOperation: vi.fn(),
  getActivePluginStoreOperations: vi.fn(),
  confirmPluginStoreOperation: vi.fn(),
  cancelPluginStoreOperation: vi.fn(),
  uninstallPluginStorePackage: vi.fn(),
}));

vi.mock("vue-router", async (importOriginal) => {
  const actual = await importOriginal();
  return { ...actual, useRouter: () => ({ push: routerPush }) };
});

vi.mock("element-plus", async (importOriginal) => {
  const actual = await importOriginal();
  return {
    ...actual,
    ElMessage: element.messages,
    ElMessageBox: { confirm: element.confirm },
  };
});

const SOURCE_GITHUB = {
  id: "s1",
  name: "官方插件仓库",
  provider: "GITHUB",
  repoUrl: "https://github.com/acme/demo",
  owner: "acme",
  repo: "demo",
  enabled: true,
  hasToken: true,
  lastSuccessAt: 1760000000000,
  lastAttemptAt: 1760000000000,
  lastError: null,
  cachedAssetCount: 2,
  truncated: false,
};
const SOURCE_GITEE_DISABLED = {
  id: "s2",
  name: "备用码云源",
  provider: "GITEE",
  repoUrl: "https://gitee.com/acme/mirror",
  owner: "acme",
  repo: "mirror",
  enabled: false,
  hasToken: false,
  lastSuccessAt: null,
  lastAttemptAt: null,
  lastError: null,
  cachedAssetCount: 0,
  truncated: false,
};
const ASSETS = [
  {
    id: "a1",
    sourceId: "s1",
    releaseId: "r2",
    releaseTag: "v2.0.0",
    releaseName: "Demo 2.0.0",
    prerelease: false,
    assetId: "remote-21",
    assetName: "plugin-demo-2.0.0.jar",
    sizeBytes: 2048,
    contentType: "application/java-archive",
    publishedAt: 1760000000000,
    exactInstalled: false,
  },
  {
    id: "a2",
    sourceId: "s1",
    releaseId: "r3",
    releaseTag: "v2.1.0-beta.1",
    releaseName: "Demo 2.1 Beta",
    prerelease: true,
    assetId: "remote-31",
    assetName: "plugin-demo-2.1.0-beta.1.jar",
    sizeBytes: 4096,
    contentType: "application/java-archive",
    publishedAt: 1760100000000,
    exactInstalled: false,
  },
];

function installApiDefaults() {
  api.getPluginStoreSources.mockResolvedValue([
    SOURCE_GITHUB,
    SOURCE_GITEE_DISABLED,
  ]);
  api.getPluginStoreAssets.mockImplementation(async (id) => ({
    source: id === "s1" ? SOURCE_GITHUB : SOURCE_GITEE_DISABLED,
    assets: id === "s1" ? ASSETS : [],
  }));
  api.getInstalledPluginStorePackages.mockResolvedValue([]);
  api.getActivePluginStoreOperations.mockResolvedValue([]);
  element.confirm.mockResolvedValue(true);
}

async function mountView({ admin = true } = {}) {
  const pinia = createPinia();
  setActivePinia(pinia);
  const userStore = useUserStore();
  userStore.userInfo = { roles: admin ? ["ROLE_ADMIN"] : ["ROLE_USER"] };
  const wrapper = mount(PluginStoreView, {
    global: {
      plugins: [pinia, ElementPlus],
      components: ElementPlusIcons,
    },
  });
  await flushPromises();
  await flushPromises();
  return wrapper;
}

describe("插件商店页", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    installApiDefaults();
  });

  it("先列源并自动加载第一个启用源的缓存资产，禁用源仍可见", async () => {
    const wrapper = await mountView();
    expect(api.getPluginStoreSources).toHaveBeenCalledTimes(1);
    expect(api.getPluginStoreAssets).toHaveBeenCalledWith("s1");
    expect(wrapper.text()).toContain("官方插件仓库");
    expect(wrapper.text()).toContain("acme/demo");
    expect(wrapper.text()).toContain("备用码云源");
    expect(wrapper.text()).toContain("已禁用");
    expect(wrapper.text()).toContain("plugin-demo-2.0.0.jar");
    expect(wrapper.text()).toContain("预发布");
    expect(wrapper.vm.selectedSourceId).toBe("s1");
    wrapper.unmount();
  });

  it("非管理员只读浏览，不显示添加源、安装和卸载控件", async () => {
    const wrapper = await mountView({ admin: false });
    expect(wrapper.text()).toContain("官方插件仓库");
    expect(wrapper.text()).not.toContain("添加源");
    expect(wrapper.find('[data-testid="install-a1"]').exists()).toBe(false);
    expect(wrapper.text()).not.toContain("卸载");
    expect(api.getActivePluginStoreOperations).not.toHaveBeenCalled();
    wrapper.unmount();
  });

  it("关键词、预发布筛选和分页在客户端缓存上工作", async () => {
    const wrapper = await mountView();
    expect(wrapper.vm.filteredAssets).toHaveLength(2);
    wrapper.vm.keyword = "beta";
    await nextTick();
    expect(wrapper.vm.filteredAssets.map((a) => a.id)).toEqual(["a2"]);
    wrapper.vm.keyword = "";
    wrapper.vm.prereleaseFilter = "stable";
    await nextTick();
    expect(wrapper.vm.filteredAssets.map((a) => a.id)).toEqual(["a1"]);
    wrapper.vm.prereleaseFilter = "all";
    wrapper.vm.pageSize = 1;
    await nextTick();
    expect(wrapper.vm.pagedAssets.map((a) => a.id)).toEqual(["a1"]);
    wrapper.vm.page = 2;
    await nextTick();
    expect(wrapper.vm.pagedAssets.map((a) => a.id)).toEqual(["a2"]);
    wrapper.unmount();
  });

  it("添加源提交候选配置，成功后选中新源并重新加载缓存", async () => {
    const created = {
      ...SOURCE_GITHUB,
      id: "s3",
      name: "新源",
      repoUrl: "https://github.com/acme/new",
      repo: "new",
    };
    api.createPluginStoreSource.mockResolvedValue(created);
    api.getPluginStoreAssets.mockResolvedValue({ source: created, assets: [] });
    const wrapper = await mountView();
    api.getPluginStoreSources.mockResolvedValue([
      SOURCE_GITHUB,
      SOURCE_GITEE_DISABLED,
      created,
    ]);

    wrapper.vm.openAddSource();
    wrapper.vm.sourceForm.name = "新源";
    wrapper.vm.sourceForm.repoUrl = " https://github.com/acme/new ";
    wrapper.vm.sourceForm.token = "token-123";
    await wrapper.vm.saveSource();
    await flushPromises();

    expect(api.createPluginStoreSource).toHaveBeenCalledWith({
      name: "新源",
      repoUrl: "https://github.com/acme/new",
      token: "token-123",
    });
    expect(wrapper.vm.selectedSourceId).toBe("s3");
    expect(api.getPluginStoreAssets).toHaveBeenLastCalledWith("s3");
    expect(element.messages.success).toHaveBeenCalledWith(
      "插件源已添加并加载目录",
    );
    wrapper.unmount();
  });

  it("编辑源留空令牌表示保留，清除令牌时显式提交 clearToken", async () => {
    api.updatePluginStoreSource.mockResolvedValue(SOURCE_GITHUB);
    const wrapper = await mountView();
    wrapper.vm.openEditSource(SOURCE_GITHUB);
    expect(wrapper.vm.sourceForm.repoUrl).toBe("https://github.com/acme/demo");
    expect(wrapper.vm.sourceForm.token).toBe("");
    wrapper.vm.sourceForm.clearToken = true;
    await wrapper.vm.saveSource();
    await flushPromises();
    expect(api.updatePluginStoreSource).toHaveBeenCalledWith("s1", {
      name: "官方插件仓库",
      repoUrl: "https://github.com/acme/demo",
      token: null,
      clearToken: true,
    });
    wrapper.unmount();
  });

  it("刷新失败保留旧列表并展示失败反馈", async () => {
    api.refreshPluginStoreSource.mockRejectedValue(
      new Error("上游服务暂时不可用"),
    );
    const failedSource = { ...SOURCE_GITHUB, lastError: "上游服务暂时不可用" };
    api.getPluginStoreSources.mockResolvedValue([failedSource]);
    api.getPluginStoreAssets.mockResolvedValue({
      source: failedSource,
      assets: ASSETS,
    });
    const wrapper = await mountView();
    await wrapper.vm.refreshSource(SOURCE_GITHUB);
    await flushPromises();
    expect(wrapper.vm.assets).toHaveLength(2);
    expect(element.messages.error).toHaveBeenCalledWith("上游服务暂时不可用");
    expect(wrapper.vm.selectedSource.lastError).toBe("上游服务暂时不可用");
    wrapper.unmount();
  });

  it("安装到等待确认时展示真实现有与候选信息，确认后才进入完成态", async () => {
    const waiting = {
      id: "op1",
      taskId: "task1",
      action: "INSTALL",
      status: "WAITING_CONFIRMATION",
      assetId: "a1",
      progress: 50,
      message: "等待确认替换",
      candidate: {
        pluginId: "plugin-demo",
        version: "2.0.0",
        pluginName: "Demo Plugin",
        sha256: "a".repeat(64),
      },
      existing: {
        pluginId: "plugin-demo",
        version: "1.0.0",
        pluginName: "Demo Plugin",
        sourceKind: "LOCAL",
        jarName: "plugin-demo-1.0.0.jar",
      },
    };
    const completed = {
      ...waiting,
      status: "COMPLETED",
      progress: 100,
      message: "已安装 plugin-demo 2.0.0",
    };
    api.installPluginStoreAsset.mockResolvedValue(waiting);
    api.confirmPluginStoreOperation.mockResolvedValue({
      ...waiting,
      message: "已确认",
    });
    api.getPluginStoreOperation.mockResolvedValue(completed);
    const wrapper = await mountView();

    await wrapper.vm.installAsset(ASSETS[0]);
    await flushPromises();
    expect(api.installPluginStoreAsset).toHaveBeenCalledWith("a1");
    expect(wrapper.vm.confirmDialogVisible).toBe(true);
    expect(wrapper.vm.operation.status).toBe("WAITING_CONFIRMATION");
    expect(wrapper.vm.operation.existing.sourceKind).toBe("LOCAL");
    expect(wrapper.vm.operation.candidate.version).toBe("2.0.0");
    expect(element.messages.success).not.toHaveBeenCalled();

    await wrapper.vm.confirmReplace();
    await flushPromises();
    await flushPromises();
    expect(api.confirmPluginStoreOperation).toHaveBeenCalledWith("op1");
    expect(api.getPluginStoreOperation).toHaveBeenCalledWith("op1");
    expect(wrapper.vm.confirmDialogVisible).toBe(false);
    expect(wrapper.vm.operation.status).toBe("COMPLETED");
    expect(element.messages.success).toHaveBeenCalledWith(
      "已安装 plugin-demo 2.0.0",
    );
    expect(api.getInstalledPluginStorePackages).toHaveBeenCalledTimes(2);
    wrapper.unmount();
  });

  it("取消替换调用 cancel 并进入 CANCELLED，不刷新成完成提示", async () => {
    const waiting = {
      id: "op2",
      taskId: "task2",
      action: "INSTALL",
      status: "WAITING_CONFIRMATION",
      assetId: "a1",
      assetName: "plugin-demo-2.0.0.jar",
      progress: 50,
      message: "等待确认替换",
      candidate: { pluginId: "plugin-demo", version: "2.0.0" },
      existing: {
        pluginId: "plugin-demo",
        version: "1.0.0",
        sourceKind: "LOCAL",
        jarName: "old.jar",
      },
    };
    api.installPluginStoreAsset.mockResolvedValue(waiting);
    api.cancelPluginStoreOperation.mockResolvedValue({
      ...waiting,
      message: "正在取消",
    });
    api.getPluginStoreOperation.mockResolvedValue({
      ...waiting,
      status: "CANCELLED",
      error: "已取消替换，未做任何更改",
      message: "已取消替换，未做任何更改",
    });
    const wrapper = await mountView();
    await wrapper.vm.installAsset(ASSETS[0]);
    await flushPromises();
    await wrapper.vm.cancelReplace();
    await flushPromises();
    await flushPromises();
    expect(api.cancelPluginStoreOperation).toHaveBeenCalledWith("op2");
    expect(wrapper.vm.operation.status).toBe("CANCELLED");
    expect(element.messages.warning).toHaveBeenCalledWith(
      "已取消替换，未做任何更改",
    );
    expect(element.messages.success).not.toHaveBeenCalled();
    wrapper.unmount();
  });

  it("包级卸载需确认并提交后台任务", async () => {
    const installed = {
      pluginId: "plugin-demo",
      version: "2.0.0",
      pluginName: "Demo Plugin",
      provider: "GITHUB",
      sourceId: "s1",
      sourceName: "官方插件仓库",
      repoUrl: "https://github.com/acme/demo",
      releaseTag: "v2.0.0",
      sha256: "b".repeat(64),
      jarName: "plugin-demo-2.0.0.jar",
      installedAt: 1760000000000,
      runtimeState: "STARTED",
      runtimeLoaded: true,
      jarExists: true,
    };
    api.getInstalledPluginStorePackages.mockResolvedValue([installed]);
    api.uninstallPluginStorePackage.mockResolvedValue({
      id: "op3",
      taskId: "task3",
      action: "UNINSTALL",
      status: "APPLYING",
      targetPluginId: "plugin-demo",
      progress: 30,
      message: "卸载中",
    });
    api.getPluginStoreOperation.mockResolvedValue({
      id: "op3",
      taskId: "task3",
      action: "UNINSTALL",
      status: "COMPLETED",
      targetPluginId: "plugin-demo",
      progress: 100,
      message: "已卸载插件 plugin-demo",
    });
    const wrapper = await mountView();
    expect(wrapper.text()).toContain("plugin-demo");
    expect(wrapper.text()).toContain("已安装商店包");

    await wrapper.vm.uninstallPackage(installed);
    await flushPromises();
    await flushPromises();
    expect(element.confirm).toHaveBeenCalledWith(
      expect.stringContaining("业务数据、扩展表数据、历史任务与日志都会保留"),
      "包级卸载",
      expect.objectContaining({ confirmButtonText: "卸载插件代码" }),
    );
    expect(api.uninstallPluginStorePackage).toHaveBeenCalledWith("plugin-demo");
    expect(wrapper.vm.operation.status).toBe("COMPLETED");
    wrapper.unmount();
  });

  it("页面刷新后恢复等待确认的操作并重新显示确认门禁", async () => {
    const waiting = {
      id: "op-restored",
      taskId: "task-restored",
      action: "INSTALL",
      status: "WAITING_CONFIRMATION",
      assetId: "a1",
      progress: 50,
      message: "等待确认替换",
      candidate: { pluginId: "plugin-demo", version: "2.0.0" },
      existing: {
        pluginId: "plugin-demo",
        version: "1.0.0",
        sourceKind: "LOCAL",
        jarName: "old.jar",
      },
    };
    api.getActivePluginStoreOperations.mockResolvedValue([waiting]);
    const wrapper = await mountView();
    expect(wrapper.vm.operation.id).toBe("op-restored");
    expect(wrapper.vm.confirmDialogVisible).toBe(true);
    expect(wrapper.vm.operation.existing.sourceKind).toBe("LOCAL");
    wrapper.unmount();
  });
});
