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
const mockGetPluginList = vi.hoisted(() => vi.fn());

vi.mock("@/api/pluginStore", () => ({
  getPluginStoreSources: vi.fn(),
  getPluginStoreAssets: vi.fn(),
  getInstalledPluginStorePackages: vi.fn(),
  getPluginStoreInstallPlan: vi.fn(),
  createPluginStoreSource: vi.fn(),
  updatePluginStoreSource: vi.fn(),
  refreshPluginStoreSource: vi.fn(),
  disablePluginStoreSource: vi.fn(),
  enablePluginStoreSource: vi.fn(),
  deletePluginStoreSource: vi.fn(),
  installPluginStoreAsset: vi.fn(),
  getPluginStoreOperation: vi.fn(),
  getActivePluginStoreOperations: vi.fn(),
  uninstallPluginStorePackage: vi.fn(),
}));

vi.mock("@/api/plugin", () => ({
  getPluginList: (...args) => mockGetPluginList(...args),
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
  filteredCount: 1,
  truncated: false,
  validationTruncated: false,
  validationStatus: "READY",
  validationProgress: 100,
  validationMessage: "目录校验完成",
  validationDone: 3,
  validationTotal: 3,
  validationTaskId: "task-ready",
  repoGeneration: 1,
  filteredGroups: [
    {
      reasonCode: "DESCRIPTOR_MISSING",
      reasonMessage: "平台插件 JAR 根目录必须包含 plugin.properties",
      count: 1,
      assetNames: ["plain-library.jar"],
    },
  ],
  createdAt: 1,
  updatedAt: 2,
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
  filteredCount: 0,
  truncated: false,
  validationTruncated: false,
  validationStatus: "IDLE",
  validationProgress: 0,
  validationMessage: null,
  validationDone: 0,
  validationTotal: 0,
  validationTaskId: null,
  repoGeneration: 0,
  filteredGroups: [],
  createdAt: 1,
  updatedAt: 2,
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
    pluginId: "plugin-demo",
    pluginVersion: "2.0.0",
    pluginName: "Fixture Platform Plugin",
    pluginClass: "com.acme.DemoPlugin",
    gameCode: "fixture_game",
    basePackage: "com.acme",
    pluginProvider: "Acme",
    hasUi: true,
    sha256: "a".repeat(64),
    requires: ">=0.1.0",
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
    pluginId: "plugin-other",
    pluginVersion: "2.1.0-beta.1",
    pluginName: "Other Platform Plugin",
    pluginClass: "com.acme.OtherPlugin",
    gameCode: null,
    basePackage: null,
    pluginProvider: "Acme",
    hasUi: false,
    sha256: "b".repeat(64),
    requires: null,
    exactInstalled: false,
  },
];
const VALIDATING_SOURCE = {
  ...SOURCE_GITHUB,
  validationStatus: "VALIDATING",
  validationProgress: 50,
  validationMessage: "已检查 1/2 个候选 JAR",
  validationDone: 1,
  validationTotal: 2,
  validationTaskId: "task-val",
};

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
  mockGetPluginList.mockResolvedValue([
    {
      pluginId: "plugin-demo",
      gameCode: "fixture_game",
      pluginName: "Fixture Game",
      running: true,
    },
  ]);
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

  it("列源并加载第一个启用源的有效目录，展示规范元数据与过滤原因", async () => {
    const wrapper = await mountView();
    expect(api.getPluginStoreSources).toHaveBeenCalledTimes(1);
    expect(api.getPluginStoreAssets).toHaveBeenCalledWith("s1");
    const text = wrapper.text();
    expect(text).toContain("官方插件仓库");
    expect(text).toContain("备用码云源");
    expect(text).toContain("已校验");
    expect(text).toContain("有效 2");
    expect(text).toContain("已过滤 1");
    expect(text).toContain("plain-library.jar");
    expect(text).toContain("plugin-demo");
    expect(text).toContain("Fixture Platform Plugin");
    expect(text).toContain("fixture_game");
    expect(text).toContain("含前端 UI");
    expect(text).toContain("纯后端插件");
    expect(text).toContain("gameCode 由扩展运行时提供");
    expect(text).toContain("plugin-demo-2.0.0.jar");
    expect(wrapper.vm.selectedSourceId).toBe("s1");
    wrapper.unmount();
  });

  it("非管理员只读浏览，不显示添加源、安装和卸载控件", async () => {
    api.getInstalledPluginStorePackages.mockResolvedValue([
      {
        pluginId: "plugin-demo",
        version: "2.0.0",
        pluginName: "Fixture Platform Plugin",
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
      },
    ]);
    const wrapper = await mountView({ admin: false });
    expect(wrapper.text()).toContain("官方插件仓库");
    expect(wrapper.text()).toContain("运行中");
    expect(wrapper.text()).not.toContain("添加源");
    expect(wrapper.find('[data-testid="install-a1"]').exists()).toBe(false);
    expect(wrapper.text()).not.toContain("卸载");
    expect(wrapper.text()).not.toContain("编辑");
    expect(wrapper.find(".plugin-card-actions").exists()).toBe(false);
    expect(api.getActivePluginStoreOperations).not.toHaveBeenCalled();
    wrapper.unmount();
  });

  it("按 sourceId 把已安装包并入源卡片，显示游戏图标与运行状态", async () => {
    const installed = {
      pluginId: "plugin-sdtd",
      version: "1.0.0",
      pluginName: "7 Days to Die 游戏服务器增强插件",
      provider: "GITHUB",
      sourceId: "s1",
      sourceName: "官方插件仓库",
      repoUrl: "https://github.com/acme/demo",
      releaseTag: "v1.0.0",
      sha256: "c".repeat(64),
      jarName: "plugin-sdtd-1.0.0.jar",
      installedAt: 1760000000000,
      runtimeState: "STARTED",
      runtimeLoaded: true,
      jarExists: true,
    };
    api.getInstalledPluginStorePackages.mockResolvedValue([installed]);
    mockGetPluginList.mockResolvedValue([
      {
        pluginId: "plugin-sdtd",
        gameCode: "sdtd",
        pluginName: "七日杀",
        running: true,
      },
    ]);
    const wrapper = await mountView();

    // 两个源 = 两张卡片：s1 已安装、s2 未安装；不会再单独多出一张已安装卡片
    expect(wrapper.findAll(".plugin-card")).toHaveLength(2);
    const card = wrapper.find('.plugin-card[data-source-id="s1"]');
    expect(card.classes()).toContain("is-installed");
    expect(card.text()).toContain("7 Days to Die 游戏服务器增强插件");
    expect(card.text()).toContain("运行中");
    expect(card.text()).toContain("plugin-sdtd");
    expect(card.text()).toContain("官方插件仓库");
    expect(card.text()).toContain("v1.0.0");
    expect(card.find(".plugin-avatar img").attributes("src")).toBe(
      "/icons/plugins/sdtd.png",
    );
    expect(mockGetPluginList).toHaveBeenCalled();

    const other = wrapper.find('.plugin-card[data-source-id="s2"]');
    expect(other.classes()).not.toContain("is-installed");
    expect(other.text()).toContain("未安装");
    expect(other.find(".plugin-avatar img").exists()).toBe(false);

    expect(wrapper.find(".installed-panel").exists()).toBe(false);
    expect(wrapper.text()).not.toContain("已安装商店包");
    wrapper.unmount();
  });

  it("l4d2 已安装卡片使用宿主高清图标", async () => {
    api.getInstalledPluginStorePackages.mockResolvedValue([
      {
        pluginId: "plugin-l4d2",
        version: "1.0.0",
        pluginName: "L4D2 游戏服务器增强插件",
        provider: "GITHUB",
        sourceId: "s1",
        sourceName: "官方插件仓库",
        repoUrl: "https://github.com/acme/demo",
        releaseTag: "v1.0.0",
        sha256: "d".repeat(64),
        jarName: "plugin-l4d2-1.0.0.jar",
        installedAt: 1760000000000,
        runtimeState: "STARTED",
        runtimeLoaded: true,
        jarExists: true,
      },
    ]);
    mockGetPluginList.mockResolvedValue([
      {
        pluginId: "plugin-l4d2",
        gameCode: "l4d2",
        pluginName: "求生之路2",
        running: true,
      },
    ]);
    const wrapper = await mountView();

    const card = wrapper.find('.plugin-card[data-source-id="s1"]');
    expect(card.find(".plugin-avatar img").attributes("src")).toBe(
      "/icons/plugins/l4d2.png",
    );
    wrapper.unmount();
  });

  it("宿主图标加载失败时回退插件 JAR 图标，再失败回退占位图标", async () => {
    api.getInstalledPluginStorePackages.mockResolvedValue([
      {
        pluginId: "plugin-l4d2",
        version: "1.0.0",
        pluginName: "L4D2 游戏服务器增强插件",
        provider: "GITHUB",
        sourceId: "s1",
        sourceName: "官方插件仓库",
        repoUrl: "https://github.com/acme/demo",
        releaseTag: "v1.0.0",
        sha256: "d".repeat(64),
        jarName: "plugin-l4d2-1.0.0.jar",
        installedAt: 1760000000000,
        runtimeState: "STARTED",
        runtimeLoaded: true,
        jarExists: true,
      },
    ]);
    mockGetPluginList.mockResolvedValue([
      {
        pluginId: "plugin-l4d2",
        gameCode: "l4d2",
        pluginName: "求生之路2",
        running: true,
      },
    ]);
    const wrapper = await mountView();

    const card = wrapper.find('.plugin-card[data-source-id="s1"]');
    let img = card.find(".plugin-avatar img");
    expect(img.attributes("src")).toBe("/icons/plugins/l4d2.png");

    await img.trigger("error");
    await nextTick();
    img = card.find(".plugin-avatar img");
    expect(img.exists()).toBe(true);
    expect(img.attributes("src")).toBe(
      "/api/pf4j/plugin/l4d2/ui/assets/icon.png",
    );

    await img.trigger("error");
    await nextTick();
    expect(card.find(".plugin-avatar img").exists()).toBe(false);
    expect(card.find(".plugin-avatar .el-icon").exists()).toBe(true);
    wrapper.unmount();
  });

  it("来源已被删除的已安装包仍以卡片保留，标记来源已移除并可卸载", async () => {
    api.getInstalledPluginStorePackages.mockResolvedValue([
      {
        pluginId: "plugin-legacy",
        version: "0.9.0",
        pluginName: "旧插件",
        provider: "GITEE",
        sourceId: "gone",
        sourceName: "已删除源",
        repoUrl: "https://gitee.com/acme/legacy",
        releaseTag: "v0.9.0",
        sha256: "e".repeat(64),
        jarName: "plugin-legacy-0.9.0.jar",
        installedAt: 1760000000000,
        runtimeState: "NOT_LOADED",
        runtimeLoaded: false,
        jarExists: true,
      },
    ]);
    mockGetPluginList.mockResolvedValue([]);
    const wrapper = await mountView();

    expect(wrapper.findAll(".plugin-card")).toHaveLength(3);
    const orphan = wrapper.find('.plugin-card[data-plugin-id="plugin-legacy"]');
    expect(orphan.attributes("data-source-id")).toBeUndefined();
    expect(orphan.text()).toContain("来源已移除");
    expect(orphan.text()).toContain("未加载");
    expect(orphan.text()).toContain("已删除源");
    expect(orphan.text()).toContain("卸载");
    wrapper.unmount();
  });

  it("图标加载失败时回退为占位图标，不影响卡片其余内容", async () => {
    api.getInstalledPluginStorePackages.mockResolvedValue([
      {
        pluginId: "plugin-demo",
        version: "2.0.0",
        pluginName: "Fixture Platform Plugin",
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
      },
    ]);
    const wrapper = await mountView();

    const card = wrapper.find('.plugin-card[data-source-id="s1"]');
    const img = card.find(".plugin-avatar img");
    expect(img.attributes("src")).toBe(
      "/api/pf4j/plugin/fixture_game/ui/assets/icon.png",
    );
    await img.trigger("error");
    expect(card.find(".plugin-avatar img").exists()).toBe(false);
    expect(card.find(".plugin-avatar .el-icon").exists()).toBe(true);
    expect(card.text()).toContain("运行中");
    wrapper.unmount();
  });

  it("关键词可搜索插件 ID、名称与 gameCode，预发布筛选与分页在有效目录上工作", async () => {
    const wrapper = await mountView();
    wrapper.vm.keyword = "fixture_game";
    await nextTick();
    expect(wrapper.vm.filteredAssets.map((a) => a.id)).toEqual(["a1"]);
    wrapper.vm.keyword = "plugin-other";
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

  it("添加源只保存并启动异步校验，不等待目录结果就返回", async () => {
    const created = {
      ...VALIDATING_SOURCE,
      id: "s3",
      name: "新源",
      repoUrl: "https://github.com/acme/new",
      repo: "new",
      cachedAssetCount: 0,
      filteredCount: 0,
      filteredGroups: [],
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
    expect(element.messages.info).toHaveBeenCalledWith(
      "插件源已添加，正在校验目录",
    );
    expect(element.messages.success).not.toHaveBeenCalled();
    expect(wrapper.vm.selectedSource.validationStatus).toBe("VALIDATING");
    expect(wrapper.text()).toContain("校验中 1/2");
    wrapper.unmount();
  });

  it("编辑源留空令牌表示保留，清除令牌显式提交并重新校验", async () => {
    const updated = { ...VALIDATING_SOURCE, validationDone: 0 };
    api.updatePluginStoreSource.mockResolvedValue(updated);
    api.getPluginStoreSources.mockResolvedValue([
      updated,
      SOURCE_GITEE_DISABLED,
    ]);
    api.getPluginStoreAssets.mockResolvedValue({ source: updated, assets: [] });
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
    expect(element.messages.info).toHaveBeenCalledWith(
      "插件源已更新，正在重新校验目录",
    );
    wrapper.unmount();
  });

  it("目录校验轮询到完成后提示有效/过滤数量并重新读取该源有效目录", async () => {
    api.getPluginStoreSources.mockResolvedValue([VALIDATING_SOURCE]);
    api.getPluginStoreAssets.mockResolvedValue({
      source: VALIDATING_SOURCE,
      assets: [],
    });
    const wrapper = await mountView();
    expect(wrapper.vm.selectedSource.validationStatus).toBe("VALIDATING");
    expect(wrapper.text()).toContain("正在下载并校验平台插件包");
    expect(wrapper.text()).not.toContain("没有符合平台插件包规范");

    api.getPluginStoreSources.mockResolvedValue([SOURCE_GITHUB]);
    api.getPluginStoreAssets.mockResolvedValue({
      source: SOURCE_GITHUB,
      assets: ASSETS,
    });
    await wrapper.vm.pollValidationSources();
    await flushPromises();

    expect(api.getPluginStoreAssets).toHaveBeenLastCalledWith("s1");
    expect(wrapper.vm.assets).toHaveLength(2);
    expect(element.messages.success).toHaveBeenCalledWith(
      "「官方插件仓库」目录校验完成：有效 2 个，已过滤 1 个",
    );
    expect(wrapper.vm.selectedSource.validationStatus).toBe("READY");
    wrapper.unmount();
  });

  it("刷新失败保留上次有效目录并显示可读错误", async () => {
    api.refreshPluginStoreSource.mockRejectedValue(
      new Error("该插件源正在校验中，请等待当前校验结束"),
    );
    const wrapper = await mountView();
    const before = wrapper.vm.assets.length;
    await wrapper.vm.refreshSource(SOURCE_GITHUB);
    await flushPromises();
    expect(wrapper.vm.assets).toHaveLength(before);
    expect(element.messages.error).toHaveBeenCalledWith(
      "该插件源正在校验中，请等待当前校验结束",
    );
    wrapper.unmount();
  });

  it("NEW 计划无需确认，直接携带 NONE 指纹提交安装任务", async () => {
    const plan = {
      action: "NEW",
      asset: ASSETS[0],
      existing: null,
      fingerprint: "NONE",
    };
    api.getPluginStoreInstallPlan.mockResolvedValue(plan);
    const preparing = {
      id: "op1",
      taskId: "task1",
      action: "INSTALL",
      status: "PREPARING",
      assetId: "a1",
      progress: 10,
      message: "正在下载",
    };
    const completed = {
      ...preparing,
      status: "COMPLETED",
      progress: 100,
      message: "已安装 plugin-demo 2.0.0",
      candidate: { pluginId: "plugin-demo", version: "2.0.0" },
    };
    api.installPluginStoreAsset.mockResolvedValue(preparing);
    api.getPluginStoreOperation.mockResolvedValue(completed);
    const wrapper = await mountView();

    await wrapper.vm.installAsset(ASSETS[0]);
    await flushPromises();
    await flushPromises();

    expect(api.getPluginStoreInstallPlan).toHaveBeenCalledWith("a1");
    expect(api.installPluginStoreAsset).toHaveBeenCalledWith("a1", {
      confirmReplace: false,
      confirmationFingerprint: "NONE",
    });
    expect(wrapper.vm.confirmDialogVisible).toBe(false);
    expect(wrapper.vm.operation.status).toBe("COMPLETED");
    expect(element.messages.success).toHaveBeenCalledWith(
      "已安装 plugin-demo 2.0.0",
    );
    expect(api.getInstalledPluginStorePackages).toHaveBeenCalledTimes(2);
    wrapper.unmount();
  });

  it("REPLACES 计划先展示现有与候选，确认前不提交任务，确认后携带指纹提交", async () => {
    const plan = {
      action: "REPLACES",
      asset: ASSETS[0],
      existing: {
        pluginId: "plugin-demo",
        version: "1.0.0",
        pluginName: "Fixture Platform Plugin",
        sourceKind: "LOCAL",
        jarName: "local-demo-1.0.0.jar",
      },
      fingerprint: "fp-local-1",
    };
    const submitting = {
      id: "op2",
      taskId: "task2",
      action: "INSTALL",
      status: "PREPARING",
      assetId: "a1",
      progress: 5,
      message: "准备下载",
    };
    const completed = {
      ...submitting,
      status: "COMPLETED",
      progress: 100,
      message: "已安装 plugin-demo 2.0.0",
    };
    api.getPluginStoreInstallPlan.mockResolvedValue(plan);
    api.installPluginStoreAsset.mockResolvedValue(submitting);
    api.getPluginStoreOperation.mockResolvedValue(completed);
    const wrapper = await mountView();

    await wrapper.vm.installAsset(ASSETS[0]);
    await flushPromises();
    expect(wrapper.vm.confirmDialogVisible).toBe(true);
    expect(wrapper.vm.pendingInstallPlan.fingerprint).toBe("fp-local-1");
    expect(wrapper.vm.pendingInstallPlan.existing.sourceKind).toBe("LOCAL");
    expect(api.installPluginStoreAsset).not.toHaveBeenCalled();

    wrapper.vm.cancelReplace();
    expect(wrapper.vm.confirmDialogVisible).toBe(false);
    expect(wrapper.vm.pendingInstallPlan).toBeNull();
    expect(api.installPluginStoreAsset).not.toHaveBeenCalled();

    await wrapper.vm.installAsset(ASSETS[0]);
    await flushPromises();
    await wrapper.vm.confirmReplace();
    await flushPromises();
    await flushPromises();
    expect(api.installPluginStoreAsset).toHaveBeenCalledWith("a1", {
      confirmReplace: true,
      confirmationFingerprint: "fp-local-1",
    });
    expect(wrapper.vm.confirmDialogVisible).toBe(false);
    expect(wrapper.vm.operation.status).toBe("COMPLETED");
    wrapper.unmount();
  });

  it("确认时后端发现现有状态变化则展示错误并保留重试入口", async () => {
    api.getPluginStoreInstallPlan.mockResolvedValue({
      action: "REPLACES",
      asset: ASSETS[0],
      existing: {
        pluginId: "plugin-demo",
        version: "1.0.0",
        sourceKind: "STORE",
        jarName: "plugin-demo-1.0.0.jar",
      },
      fingerprint: "fp-old",
    });
    api.installPluginStoreAsset.mockRejectedValue(
      new Error(
        "检测到同 ID 已安装插件，现有状态已变化或尚未确认替换，请重新获取安装计划",
      ),
    );
    const wrapper = await mountView();
    await wrapper.vm.installAsset(ASSETS[0]);
    await flushPromises();
    await wrapper.vm.confirmReplace();
    await flushPromises();
    expect(element.messages.error).toHaveBeenCalledWith(
      "检测到同 ID 已安装插件，现有状态已变化或尚未确认替换，请重新获取安装计划",
    );
    expect(wrapper.vm.confirmDialogVisible).toBe(true);
    expect(wrapper.vm.operation).toBeNull();
    wrapper.unmount();
  });

  it("包级卸载需确认并提交后台任务", async () => {
    const installed = {
      pluginId: "plugin-demo",
      version: "2.0.0",
      pluginName: "Fixture Platform Plugin",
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
    expect(wrapper.find('.plugin-card[data-source-id="s1"]').text()).toContain(
      "卸载",
    );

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

  it("页面刷新后恢复进行中的安装操作并继续轮询", async () => {
    const active = {
      id: "op-restored",
      taskId: "task-restored",
      action: "INSTALL",
      status: "PREPARING",
      assetId: "a1",
      progress: 30,
      message: "正在下载",
    };
    api.getActivePluginStoreOperations.mockResolvedValue([active]);
    api.getPluginStoreOperation.mockResolvedValue({
      ...active,
      status: "COMPLETED",
      progress: 100,
      message: "已安装 plugin-demo 2.0.0",
    });
    const wrapper = await mountView();
    await flushPromises();
    await flushPromises();
    expect(wrapper.vm.operation.id).toBe("op-restored");
    expect(wrapper.vm.operation.status).toBe("COMPLETED");
    expect(element.messages.success).toHaveBeenCalledWith(
      "已安装 plugin-demo 2.0.0",
    );
    wrapper.unmount();
  });
});
