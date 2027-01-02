import { beforeEach, describe, expect, it, vi } from "vitest";
import { flushPromises, mount } from "@vue/test-utils";
import ElementPlus from "element-plus";
import * as ElementPlusIcons from "@element-plus/icons-vue";
import { createPinia, setActivePinia } from "pinia";

const mocks = vi.hoisted(() => ({
  getLobby: vi.fn(),
  copy: vi.fn(),
  message: { success: vi.fn(), error: vi.fn(), warning: vi.fn() },
}));

vi.mock("@/api/serverLobby", () => ({
  getPublicServerLobby: (...args) => mocks.getLobby(...args),
}));
vi.mock("@/utils", () => ({
  copyToClipboard: (...args) => mocks.copy(...args),
}));
vi.mock("element-plus", async (importOriginal) => ({
  ...(await importOriginal()),
  ElMessage: mocks.message,
}));

import ServerLobbyPage from "@/views/server-lobby/index.vue";

const steam = {
  instanceId: 1,
  instanceName: "曙光合作战役",
  gameCode: "l4d2",
  gameName: "求生之路2",
  description: "四人合作生存射击战役服。",
  iconUrl: "/icons/l4d2.jpg",
  hostName: "华东节点",
  status: "running",
  statusText: "在线",
  address: "play.example.com",
  port: 27015,
  endpoint: "play.example.com:27015",
  connectionType: "steam",
  launchUrl: "steam://connect/play.example.com:27015",
  launchLabel: "Steam 一键连接",
  connectCommand: "connect play.example.com:27015",
  connectHint: "点击后通过 Steam 连接。",
  onlinePlayers: 6,
  maxPlayers: 16,
};

const mc = {
  instanceId: 2,
  instanceName: "像素创造岛",
  gameCode: "minecraft",
  gameName: "Minecraft Server",
  description: "自由建造与生存的社区世界。",
  iconUrl: "/icons/mc.png",
  hostName: "华南节点",
  status: "running",
  statusText: "在线",
  address: "203.0.113.20",
  port: 25565,
  endpoint: "203.0.113.20:25565",
  connectionType: "copy",
  connectHint: "复制地址后在多人游戏中加入。",
  onlinePlayers: 12,
  maxPlayers: 30,
};

async function mountPage() {
  const pinia = createPinia();
  setActivePinia(pinia);
  const wrapper = mount(ServerLobbyPage, {
    global: { plugins: [pinia, ElementPlus], components: ElementPlusIcons },
  });
  await flushPromises();
  await flushPromises();
  return wrapper;
}

describe("public standalone ServerLobbyPage", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    localStorage.clear();
    mocks.getLobby.mockResolvedValue([steam, mc]);
    mocks.copy.mockResolvedValue(undefined);
  });

  it("renders public read-only lobby without admin chrome or management actions", async () => {
    const wrapper = await mountPage();
    expect(mocks.getLobby).toHaveBeenCalledTimes(1);
    expect(localStorage.getItem("token")).toBeNull();
    expect(wrapper.find(".sidebar").exists()).toBe(false);
    expect(wrapper.find(".main-layout").exists()).toBe(false);
    expect(wrapper.findAll('[data-testid="lobby-card"]')).toHaveLength(2);
    expect(wrapper.text()).toContain("曙光合作战役");
    expect(wrapper.text()).toContain("四人合作生存射击战役服");
    expect(wrapper.text()).toContain("6 / 16");
    expect(wrapper.text()).not.toContain("连接设置");
    expect(wrapper.text()).not.toContain("管理实例");
    expect(wrapper.get('[data-testid="lobby-launch"]').attributes("href")).toBe(
      "steam://connect/play.example.com:27015",
    );

    await wrapper.get('[aria-label="复制地址 曙光合作战役"]').trigger("click");
    expect(mocks.copy).toHaveBeenCalledWith("play.example.com:27015");
    wrapper.unmount();
  });

  it("supports keyword search and game pill filters with empty state reset", async () => {
    const wrapper = await mountPage();
    const input = wrapper.get('[data-testid="lobby-search"]');
    await input.setValue("像素创造");
    expect(wrapper.findAll('[data-testid="lobby-card"]')).toHaveLength(1);
    expect(wrapper.text()).toContain("像素创造岛");

    await input.setValue("不存在的名字xyz");
    expect(wrapper.text()).toContain("没有匹配的服务器");
    await wrapper.get(".pill-cta").trigger("click");
    expect(wrapper.findAll('[data-testid="lobby-card"]')).toHaveLength(2);

    const mcPill = wrapper
      .findAll(".game-pill")
      .find((button) => button.text().includes("Minecraft Server"));
    await mcPill.trigger("click");
    expect(wrapper.findAll('[data-testid="lobby-card"]')).toHaveLength(1);
    expect(wrapper.text()).toContain("像素创造岛");
    wrapper.unmount();
  });

  it("shows a retryable page error without navigating to login", async () => {
    mocks.getLobby.mockRejectedValueOnce(new Error("目录网络异常"));
    const wrapper = await mountPage();
    expect(wrapper.get('[role="alert"]').text()).toContain("目录网络异常");
    mocks.getLobby.mockResolvedValueOnce([steam]);
    await wrapper.get(".text-retry").trigger("click");
    await flushPromises();
    expect(wrapper.findAll('[data-testid="lobby-card"]')).toHaveLength(1);
    expect(window.location.pathname).not.toBe("/login");
    wrapper.unmount();
  });
});
