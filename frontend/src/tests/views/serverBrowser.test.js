import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { flushPromises, mount } from "@vue/test-utils";
import ElementPlus, { ElButton, ElCheckbox, ElInput } from "element-plus";
import * as ElementPlusIcons from "@element-plus/icons-vue";
import { createPinia, setActivePinia } from "pinia";

const mocks = vi.hoisted(() => ({
  getList: vi.fn(),
  updateConnection: vi.fn(),
  copy: vi.fn(),
  routerPush: vi.fn(),
  message: { success: vi.fn(), error: vi.fn(), warning: vi.fn() },
}));

vi.mock("@/api/serverBrowser", () => ({
  getServerBrowserList: (...args) => mocks.getList(...args),
  updateServerConnection: (...args) => mocks.updateConnection(...args),
}));
vi.mock("@/utils", () => ({
  copyToClipboard: (...args) => mocks.copy(...args),
}));
vi.mock("vue-router", async (importOriginal) => ({
  ...(await importOriginal()),
  useRouter: () => ({ push: mocks.routerPush }),
}));
vi.mock("element-plus", async (importOriginal) => ({
  ...(await importOriginal()),
  ElMessage: mocks.message,
}));

import ServerBrowserPage from "@/views/server-browser/index.vue";

const steamServer = {
  instanceId: 101,
  instanceName: "周末合作战役",
  gameCode: "l4d2",
  gameName: "求生之路2",
  description: "四人合作对抗丧尸潮的战役服务器，欢迎新玩家加入。",
  iconUrl: "/icons/l4d2.jpg",
  deployType: "docker",
  status: "running",
  statusText: "运行中",
  connectable: true,
  hostId: 1,
  hostName: "上海节点",
  hostIp: "203.0.113.8",
  address: "203.0.113.8",
  port: 27015,
  endpoint: "203.0.113.8:27015",
  connectionType: "steam",
  steamAppId: 550,
  launchUrl: "steam://connect/203.0.113.8:27015",
  launchLabel: "Steam 连接",
  connectCommand: "connect 203.0.113.8:27015",
  connectHint: "点击后通过 Steam 连接。",
  onlinePlayers: 4,
  maxPlayers: 12,
};

const stoppedMinecraft = {
  instanceId: 102,
  instanceName: "建筑生存服",
  gameCode: "minecraft",
  gameName: "Minecraft",
  description: "社区长期生存与建筑世界。",
  iconUrl: "/icons/mc.png",
  deployType: "docker-compose",
  status: "stopped",
  statusText: "已停止",
  connectable: false,
  unavailableReason: "实例当前已停止",
  hostName: "本地主机",
  hostIp: "192.168.1.20",
  address: "192.168.1.20",
  port: 25565,
  endpoint: "192.168.1.20:25565",
  connectionType: "copy",
  onlinePlayers: 0,
};

async function mountPage() {
  const pinia = createPinia();
  setActivePinia(pinia);
  const wrapper = mount(ServerBrowserPage, {
    global: {
      plugins: [pinia, ElementPlus],
      components: ElementPlusIcons,
    },
  });
  await flushPromises();
  await flushPromises();
  return wrapper;
}

describe("ServerBrowserPage", () => {
  beforeEach(() => {
    vi.clearAllMocks();
    mocks.getList.mockResolvedValue([steamServer, stoppedMinecraft]);
    mocks.copy.mockResolvedValue(undefined);
    mocks.updateConnection.mockImplementation(async (id, body) => ({
      ...steamServer,
      instanceId: id,
      address: body.address || steamServer.address,
      port: body.port || steamServer.port,
      endpoint: body.address
        ? `${body.address}:${body.port || steamServer.port}`
        : steamServer.endpoint,
      launchUrl: body.address
        ? `steam://connect/${body.address}:${body.port || steamServer.port}`
        : steamServer.launchUrl,
      configuredConnectAddress: body.address || null,
    }));
  });

  afterEach(() => {
    document.body.innerHTML = "";
  });

  it("defaults to connectable servers and renders card description and Steam actions", async () => {
    const wrapper = await mountPage();
    expect(wrapper.findAll('[data-testid="server-card"]')).toHaveLength(1);
    expect(wrapper.text()).toContain("周末合作战役");
    expect(wrapper.text()).toContain("四人合作对抗丧尸潮");
    expect(wrapper.text()).toContain("4 / 12");
    expect(wrapper.text()).not.toContain("建筑生存服");
    expect(wrapper.text()).not.toContain("rconPassword");

    const launch = wrapper.get('[data-testid="launch-server"]');
    expect(launch.attributes("href")).toBe("steam://connect/203.0.113.8:27015");

    await wrapper.get('[aria-label="复制地址 周末合作战役"]').trigger("click");
    expect(mocks.copy).toHaveBeenCalledWith("203.0.113.8:27015");
    await wrapper.get('[aria-label="复制命令 周末合作战役"]').trigger("click");
    expect(mocks.copy).toHaveBeenCalledWith("connect 203.0.113.8:27015");
    wrapper.unmount();
  });

  it("toggles stopped cards, filters by keyword and shows empty state", async () => {
    const wrapper = await mountPage();
    await wrapper.getComponent(ElCheckbox).setValue(false);
    expect(wrapper.findAll('[data-testid="server-card"]')).toHaveLength(2);
    expect(
      wrapper.get('[data-testid="connect-disabled"]').attributes("disabled"),
    ).toBeDefined();

    const input = wrapper.getComponent(ElInput);
    await input.setValue("建筑生存");
    expect(wrapper.findAll('[data-testid="server-card"]')).toHaveLength(1);
    expect(wrapper.text()).toContain("建筑生存服");

    await input.setValue("绝不存在的名字");
    expect(wrapper.text()).toContain("没有符合条件的服务器");
    await wrapper.get(".empty-state button").trigger("click");
    expect(wrapper.findAll('[data-testid="server-card"]')).toHaveLength(1);
    wrapper.unmount();
  });

  it("saves a player address override and updates the Steam link", async () => {
    const wrapper = await mountPage();
    const editButton = wrapper
      .findAllComponents(ElButton)
      .find((button) => button.text().trim() === "连接设置");
    expect(editButton).toBeTruthy();
    await editButton.trigger("click");
    await new Promise((resolve) => setTimeout(resolve, 60));
    await flushPromises();

    expect(wrapper.text()).toContain("玩家连接设置");
    const addressComponent = wrapper
      .findAllComponents(ElInput)
      .find((input) =>
        String(input.props("placeholder") || "").includes("play.example.com"),
      );
    expect(addressComponent).toBeTruthy();
    await addressComponent.find("input").setValue("play.example.com");
    await flushPromises();

    const saveButton = wrapper
      .findAllComponents(ElButton)
      .find((button) => button.text().trim() === "保存设置");
    expect(saveButton).toBeTruthy();
    await saveButton.trigger("click");
    await flushPromises();
    await flushPromises();

    expect(mocks.updateConnection).toHaveBeenCalledWith(
      101,
      expect.objectContaining({
        address: "play.example.com",
      }),
    );
    expect(
      wrapper.get('[data-testid="launch-server"]').attributes("href"),
    ).toBe("steam://connect/play.example.com:27015");
    wrapper.unmount();
  });
});
