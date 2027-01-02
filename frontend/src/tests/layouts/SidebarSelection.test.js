import { beforeEach, describe, expect, it, vi } from "vitest";
import { mount } from "@vue/test-utils";
import { createPinia, setActivePinia } from "pinia";
import { nextTick, ref } from "vue";

const mockRoute = {
  path: "/extensions/app/l4d2/server-info",
  query: {},
  matched: [],
};
const mockRouter = {
  push: vi.fn().mockResolvedValue(),
};

vi.mock("vue-router", async (importOriginal) => {
  const actual = await importOriginal();
  return {
    ...actual,
    useRoute: () => mockRoute,
    useRouter: () => mockRouter,
  };
});

vi.mock("@/api/plugin", () => ({
  getPluginList: vi.fn(),
  getPluginManifestByPluginId: vi.fn(),
}));

vi.mock("@/plugins/communication/pluginCommunication", () => ({
  sendPluginNavigate: vi.fn(),
}));

vi.mock("@/plugins/wujie/apps.config", () => ({
  generateWujieAppName: (gameCode) => `game-${gameCode}`,
}));

import { getPluginList, getPluginManifestByPluginId } from "@/api/plugin";
import Sidebar from "@/layouts/Sidebar.vue";

const slotStub = {
  template: "<div><slot /></div>",
};

beforeEach(() => {
  setActivePinia(createPinia());
  vi.clearAllMocks();
  mockRoute.path = "/extensions/app/l4d2/server-info";
  mockRoute.matched = [];
  getPluginList.mockResolvedValue([
    { pluginId: "plugin-l4d2", pluginName: "求生之路2", running: true },
  ]);
  getPluginManifestByPluginId.mockResolvedValue({
    gameCode: "l4d2",
    gameName: "求生之路2",
    frontend: {
      menus: [
        { path: "/dashboard", title: "仪表盘", order: 1 },
        { path: "/config", title: "配置管理", order: 2 },
        { path: "/server-info", title: "服务器信息", parent: "/config", order: 1 },
      ],
    },
  });
});

async function flushMenuLoad(expectedText = "服务器信息") {
  for (let i = 0; i < 30; i++) {
    await nextTick();
    await Promise.resolve();
    if (document.body.textContent.includes(expectedText)) return;
    await new Promise((resolve) => setTimeout(resolve, 0));
  }
}

function mountSidebar(collapsed = false) {
  return mount(Sidebar, {
    props: { collapsed },
    global: {
      stubs: {
        "el-scrollbar": slotStub,
        "el-icon": slotStub,
        // 顶部 Logo 仍使用 Element 的 Monitor；插件图标失败时回退 Compass。
        Monitor: slotStub,
        Compass: slotStub,
      },
    },
  });
}

describe("Sidebar active selection", () => {
  it("renders all 9 host menu entries with the built-in nav icon set", async () => {
    const wrapper = mountSidebar();
    await flushMenuLoad();

    const icons = wrapper.findAll("svg.sidebar-nav-icon");
    expect(icons.map((icon) => icon.attributes("data-icon"))).toEqual([
      "overview",
      "hosts",
      "containers",
      "instances",
      "servers",
      "games",
      "tasks",
      "store",
      "settings",
    ]);
    for (const icon of icons) {
      expect(icon.attributes("viewBox")).toBe("0 0 24 24");
      expect(icon.attributes("stroke")).toBe("currentColor");
    }
  });

  it("removes the legacy 插件扩展 menu but keeps 插件商店 and plugin entries", async () => {
    const wrapper = mountSidebar();
    await flushMenuLoad();

    expect(wrapper.text()).toContain("插件商店");
    expect(wrapper.text()).not.toContain("插件扩展");
    expect(wrapper.text()).not.toContain("插件列表");
    expect(wrapper.text()).toContain("求生之路2");
  });

  it("marks only the current leaf as active", async () => {
    const wrapper = mountSidebar();
    await flushMenuLoad();
    const activeLeaves = wrapper.findAll(".el-menu-item.is-active");
    expect(activeLeaves).toHaveLength(1);
    expect(activeLeaves[0].text()).toContain("服务器信息");
  });

  it("retains ancestor expansion without treating it as a selected leaf", async () => {
    const wrapper = mountSidebar();
    await flushMenuLoad();

    const activeAncestorTitles = wrapper.findAll(
      ".el-sub-menu.is-active > .el-sub-menu__title"
    );
    expect(activeAncestorTitles.length).toBeGreaterThan(0);
    expect(wrapper.findAll(".el-menu-item.is-active")).toHaveLength(1);
  });

  it("keeps the unique leaf when the sidebar is collapsed", async () => {
    const wrapper = mountSidebar(true);
    await flushMenuLoad();

    const menu = wrapper.findComponent({ name: "ElMenu" });
    expect(menu.props("defaultActive")).toBe(
      "/extensions/app/l4d2/server-info"
    );
    expect(menu.classes()).toContain("el-menu--collapse");
  });

  it("does not retain a plugin leaf selection outside the plugin tree", async () => {
    mockRoute.path = "/services/instances/list";
    const wrapper = mountSidebar();
    await flushMenuLoad("求生之路2");

    expect(wrapper.findAll(".el-menu-item.is-active")).toHaveLength(1);
    expect(
      wrapper
        .findAll(".el-menu-item.is-active")
        .some((item) => item.text().includes("服务器信息"))
    ).toBe(false);
  });
});

describe("Sidebar plugin entry icon", () => {
  it("prefers the host high-resolution icon over the plugin manifest icon", async () => {
    getPluginManifestByPluginId.mockResolvedValue({
      gameCode: "minecraft",
      gameName: "我的世界",
      icon: "/api/pf4j/plugin/minecraft/ui/assets/icon.png",
      frontend: { menus: [{ path: "/dashboard", title: "概览", order: 1 }] },
    });
    const wrapper = mountSidebar(false);
    await flushMenuLoad("概览");

    const img = wrapper.find(".plugin-entry-icon img");
    expect(img.exists()).toBe(true);
    expect(img.attributes("src")).toBe("/icons/plugins/minecraft.png");
  });

  it.each([
    ["l4d2", "求生之路2"],
    ["stardew", "星露谷物语"],
  ])(
    "uses the host high-resolution icon when %s ships no manifest.icon",
    async (gameCode, pluginName) => {
      getPluginList.mockResolvedValue([
        { pluginId: `plugin-${gameCode}`, pluginName, running: true },
      ]);
      getPluginManifestByPluginId.mockResolvedValue({
        gameCode,
        gameName: pluginName,
        icon: null,
        frontend: {
          menus: [{ path: "/dashboard", title: "概览", order: 1 }],
        },
      });
      const wrapper = mountSidebar(false);
      await flushMenuLoad(pluginName);

      const img = wrapper.find(".plugin-entry-icon img");
      expect(img.exists()).toBe(true);
      expect(img.attributes("src")).toBe(`/icons/plugins/${gameCode}.png`);
    }
  );

  it("falls back to the manifest icon when the host icon fails, then to Compass", async () => {
    getPluginManifestByPluginId.mockResolvedValue({
      gameCode: "l4d2",
      gameName: "求生之路2",
      icon: "/api/pf4j/plugin/l4d2/ui/assets/icon.png",
      frontend: { menus: [{ path: "/dashboard", title: "图标回退测试页", order: 1 }] },
    });
    const wrapper = mountSidebar(false);
    await flushMenuLoad("图标回退测试页");

    let img = wrapper.find(".plugin-entry-icon img");
    expect(img.exists()).toBe(true);
    expect(img.attributes("src")).toBe("/icons/plugins/l4d2.png");
    await img.trigger("error");
    await nextTick();

    img = wrapper.find(".plugin-entry-icon img");
    expect(img.exists()).toBe(true);
    expect(img.attributes("src")).toBe(
      "/api/pf4j/plugin/l4d2/ui/assets/icon.png"
    );

    await img.trigger("error");
    await nextTick();
    expect(wrapper.find(".plugin-entry-icon").exists()).toBe(false);
  });

  it("uses manifest.icon for a game without a host icon and falls back to Compass on failure", async () => {
    getPluginManifestByPluginId.mockResolvedValue({
      gameCode: "fixture_game",
      gameName: "示例游戏",
      icon: "/api/pf4j/plugin/fixture_game/ui/assets/icon.png",
      frontend: { menus: [{ path: "/dashboard", title: "图标回退测试页", order: 1 }] },
    });
    const wrapper = mountSidebar(false);
    await flushMenuLoad("图标回退测试页");

    const img = wrapper.find(".plugin-entry-icon img");
    expect(img.exists()).toBe(true);
    expect(img.attributes("src")).toBe(
      "/api/pf4j/plugin/fixture_game/ui/assets/icon.png"
    );
    await img.trigger("error");
    await nextTick();

    expect(wrapper.find(".plugin-entry-icon").exists()).toBe(false);
  });
});
