import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";
import { mount } from "@vue/test-utils";
import ElementPlus from "element-plus";
import InstanceConsoleTerminal from "@/components/instance/InstanceConsoleTerminal.vue";
import { createInstanceConsole } from "@/utils/websocket";

const mockTerminal = vi.hoisted(() => ({
  dataHandler: null,
  resizeHandler: null,
  write: vi.fn(),
  writeln: vi.fn(),
  focus: vi.fn(),
  open: vi.fn(),
  loadAddon: vi.fn(),
  dispose: vi.fn(),
  clear: vi.fn(),
  reset: vi.fn(),
  paste: vi.fn(),
  getSelection: vi.fn(() => ""),
  attachCustomKeyEventHandler: vi.fn(),
  cols: 100,
  rows: 30,
  onData: vi.fn((handler) => {
    mockTerminal.dataHandler = handler;
  }),
  onResize: vi.fn((handler) => {
    mockTerminal.resizeHandler = handler;
  }),
}));

const mockWsClient = vi.hoisted(() => ({
  connect: vi.fn().mockResolvedValue(undefined),
  close: vi.fn(),
  isConnected: vi.fn(() => true),
  send: vi.fn(),
  options: null,
}));

const mockFitAddon = vi.hoisted(() => ({
  fit: vi.fn(),
  proposeDimensions: vi.fn(() => ({ cols: 100, rows: 30 })),
}));

const mockSearchAddon = vi.hoisted(() => ({
  clearDecorations: vi.fn(),
  findNext: vi.fn(),
  findPrevious: vi.fn(),
}));

vi.mock("xterm", () => ({
  Terminal: vi.fn(function Terminal() {
    return mockTerminal;
  }),
}));

vi.mock("xterm-addon-fit", () => ({
  FitAddon: vi.fn(function FitAddon() {
    return mockFitAddon;
  }),
}));

vi.mock("xterm-addon-search", () => ({
  SearchAddon: vi.fn(function SearchAddon() {
    return mockSearchAddon;
  }),
}));

vi.mock("xterm-addon-web-links", () => ({
  WebLinksAddon: vi.fn(function WebLinksAddon() {}),
}));

vi.mock("@/utils/websocket", () => ({
  createInstanceConsole: vi.fn((options) => {
    mockWsClient.options = options;
    return mockWsClient;
  }),
}));

describe("InstanceConsoleTerminal", () => {
  let originalResizeObserver;
  let originalRequestAnimationFrame;
  let originalCancelAnimationFrame;

  beforeEach(() => {
    vi.clearAllMocks();
    mockTerminal.dataHandler = null;
    mockTerminal.resizeHandler = null;
    mockWsClient.options = null;
    mockWsClient.isConnected.mockReturnValue(true);
    mockWsClient.connect.mockResolvedValue(undefined);

    originalResizeObserver = global.ResizeObserver;
    originalRequestAnimationFrame = global.requestAnimationFrame;
    originalCancelAnimationFrame = global.cancelAnimationFrame;
    global.ResizeObserver = class ResizeObserver {
      observe = vi.fn();
      disconnect = vi.fn();
    };
    global.requestAnimationFrame = vi.fn((callback) => {
      callback();
      return 1;
    });
    global.cancelAnimationFrame = vi.fn();
  });

  afterEach(() => {
    global.ResizeObserver = originalResizeObserver;
    global.requestAnimationFrame = originalRequestAnimationFrame;
    global.cancelAnimationFrame = originalCancelAnimationFrame;
  });

  async function mountTerminal() {
    const wrapper = mount(InstanceConsoleTerminal, {
      props: { instanceId: "10" },
      global: {
        plugins: [ElementPlus],
      },
    });
    await new Promise((resolve) => setTimeout(resolve, 0));
    return wrapper;
  }

  it("uses the instance console endpoint with raw PTY input", async () => {
    const wrapper = await mountTerminal();

    expect(createInstanceConsole).toHaveBeenCalledWith(
      expect.objectContaining({ instanceId: "10" }),
    );
    expect(mockTerminal.dataHandler).toBeTypeOf("function");

    mockTerminal.dataHandler("ls\r");
    expect(mockWsClient.send).toHaveBeenCalledWith({
      type: "input",
      data: "ls\r",
    });

    wrapper.unmount();
  });

  it("writes PTY output once and syncs the terminal size", async () => {
    const wrapper = await mountTerminal();
    mockWsClient.options.onOpen();

    mockTerminal.resizeHandler({ cols: 132, rows: 41 });
    expect(mockWsClient.send).toHaveBeenCalledWith({
      type: "resize",
      cols: 132,
      rows: 41,
    });

    mockWsClient.options.onMessage({
      data: JSON.stringify({ type: "output", data: "file-a\r\n" }),
    });
    expect(mockTerminal.write).toHaveBeenCalledTimes(1);
    expect(mockTerminal.write).toHaveBeenCalledWith("file-a\r\n");

    wrapper.unmount();
  });

  it("closes the websocket and disposes xterm when unmounted", async () => {
    const wrapper = await mountTerminal();

    wrapper.unmount();
    expect(mockWsClient.close).toHaveBeenCalled();
    expect(mockTerminal.dispose).toHaveBeenCalled();
  });
});
