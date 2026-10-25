<template>
  <div
    ref="terminalWrapperRef"
    class="instance-console-terminal"
    :class="{ 'is-fullscreen': isFullscreen }"
  >
    <div class="terminal-toolbar">
      <div class="toolbar-status">
        <el-tag
          :type="connected ? 'success' : reconnecting ? 'warning' : 'danger'"
          size="small"
          effect="dark"
        >
          <el-icon v-if="connecting || reconnecting" class="is-loading">
            <Loading />
          </el-icon>
          <el-icon v-else>
            <component :is="connected ? CircleCheck : CircleClose" />
          </el-icon>
          {{
            connected
              ? "已连接"
              : connecting
                ? "连接中..."
                : reconnecting
                  ? "重连中"
                  : "未连接"
          }}
        </el-tag>
        <span class="terminal-size">{{ terminalSizeLabel }}</span>
      </div>

      <el-button-group class="toolbar-actions">
        <el-button size="small" title="复制" @click="copySelection">
          <el-icon><DocumentCopy /></el-icon>
        </el-button>
        <el-button size="small" title="粘贴" @click="pasteToTerminal">
          <el-icon><DocumentAdd /></el-icon>
        </el-button>
        <el-button size="small" title="搜索" @click="toggleSearch">
          <el-icon><Search /></el-icon>
        </el-button>
        <el-button size="small" title="清屏" @click="clearTerminal">
          <el-icon><Delete /></el-icon>
        </el-button>
        <el-button
          size="small"
          :title="isFullscreen ? '退出全屏' : '全屏'"
          @click="toggleFullscreen"
        >
          <el-icon><FullScreen /></el-icon>
        </el-button>
        <el-button
          size="small"
          :disabled="connected || connecting"
          title="重新连接"
          @click="reconnect"
        >
          <el-icon><RefreshRight /></el-icon>
        </el-button>
      </el-button-group>
    </div>

    <div v-show="searchVisible" class="terminal-search">
      <el-input
        ref="searchInputRef"
        v-model="searchKeyword"
        placeholder="搜索..."
        size="small"
        class="search-input"
        @keyup.enter="findNext"
      >
        <template #append>
          <el-button size="small" title="上一个" @click="findPrevious">
            <el-icon><ArrowUp /></el-icon>
          </el-button>
          <el-button size="small" title="下一个" @click="findNext">
            <el-icon><ArrowDown /></el-icon>
          </el-button>
        </template>
      </el-input>
      <el-checkbox v-model="searchCaseSensitive" size="small">
        区分大小写
      </el-checkbox>
      <el-button link size="small" title="关闭搜索" @click="toggleSearch">
        <el-icon><Close /></el-icon>
      </el-button>
    </div>

    <div ref="terminalRef" class="terminal-host" />
  </div>
</template>

<script setup>
import {
  ref,
  computed,
  nextTick,
  onBeforeUnmount,
  onMounted,
} from "vue";
import { ElMessage } from "element-plus";
import {
  ArrowDown,
  ArrowUp,
  CircleCheck,
  CircleClose,
  Close,
  Delete,
  DocumentAdd,
  DocumentCopy,
  FullScreen,
  Loading,
  RefreshRight,
  Search,
} from "@element-plus/icons-vue";
import { Terminal } from "xterm";
import { FitAddon } from "xterm-addon-fit";
import { SearchAddon } from "xterm-addon-search";
import { WebLinksAddon } from "xterm-addon-web-links";
import "xterm/css/xterm.css";
import { createInstanceConsole } from "@/utils/websocket";
import { nightOpsTerminalTheme } from "@/utils/terminalTheme";

const props = defineProps({
  instanceId: {
    type: [String, Number],
    required: true,
  },
});

const emit = defineEmits(["connection-change"]);

const terminalWrapperRef = ref(null);
const terminalRef = ref(null);
const searchInputRef = ref(null);

const connected = ref(false);
const connecting = ref(false);
const reconnecting = ref(false);
const isFullscreen = ref(false);
const searchVisible = ref(false);
const searchKeyword = ref("");
const searchCaseSensitive = ref(false);
const terminalSize = ref({ cols: 0, rows: 0 });

let terminal = null;
let fitAddon = null;
let searchAddon = null;
let wsClient = null;
let resizeObserver = null;
let resizeFrame = null;
let lastSentSize = "";
let isUnmounted = false;

const terminalSizeLabel = computed(() => {
  if (!terminalSize.value.cols || !terminalSize.value.rows) {
    return "-- x --";
  }
  return `${terminalSize.value.cols} x ${terminalSize.value.rows}`;
});

function setConnectionState(state) {
  connected.value = state === "connected";
  connecting.value = state === "connecting";
  reconnecting.value = state === "reconnecting";
  emit("connection-change", {
    connected: connected.value,
    connecting: connecting.value,
  });
}

function writeSystemMessage(message, color = "90") {
  terminal?.writeln(`\r\n\x1b[${color}m[系统] ${message}\x1b[0m`);
}

function resetTerminalView() {
  setConnectionState("disconnected");
  searchVisible.value = false;
  searchKeyword.value = "";
  searchAddon?.clearDecorations();
}

function initTerminal() {
  if (!terminalRef.value || terminal) {
    return;
  }

  terminal = new Terminal({
    fontSize: 14,
    fontFamily: 'Consolas, "Courier New", monospace, "Microsoft YaHei"',
    theme: nightOpsTerminalTheme,
    cursorBlink: true,
    cursorStyle: "block",
    scrollback: 10000,
    tabStopWidth: 4,
    allowProposedApi: true,
    rightClickSelectsWord: true,
    windowsMode: true,
  });

  fitAddon = new FitAddon();
  searchAddon = new SearchAddon();
  terminal.loadAddon(fitAddon);
  terminal.loadAddon(searchAddon);
  terminal.loadAddon(new WebLinksAddon());

  terminal.open(terminalRef.value);
  terminal.focus();

  terminal.onData((data) => {
    if (wsClient?.isConnected()) {
      wsClient.send({ type: "input", data });
    }
  });

  terminal.onResize(({ cols, rows }) => {
    terminalSize.value = { cols, rows };
    syncTerminalSize(cols, rows);
  });

  terminal.attachCustomKeyEventHandler(handleTerminalKeyDown);

  resizeObserver = new ResizeObserver(scheduleFit);
  resizeObserver.observe(terminalWrapperRef.value);
  scheduleFit();
}

function scheduleFit() {
  if (resizeFrame) {
    cancelAnimationFrame(resizeFrame);
  }
  resizeFrame = requestAnimationFrame(() => {
    resizeFrame = null;
    if (!fitAddon || !terminalWrapperRef.value) {
      return;
    }
    try {
      fitAddon.fit();
      nextTick(syncTerminalSize);
    } catch (error) {
      console.warn("[InstanceConsole] Terminal fit failed:", error);
    }
  });
}

function syncTerminalSize(
  cols = terminal?.cols,
  rows = terminal?.rows,
  { force = false } = {},
) {
  if (!wsClient?.isConnected() || !cols || !rows) {
    return;
  }

  const sizeKey = `${cols}x${rows}`;
  if (!force && sizeKey === lastSentSize) {
    return;
  }
  lastSentSize = sizeKey;
  wsClient.send({ type: "resize", cols, rows });
}

function connectWebSocket() {
  closeWebSocket();
  if (isUnmounted) {
    return;
  }

  resetTerminalView();
  setConnectionState("connecting");
  lastSentSize = "";
  terminal?.focus();

  wsClient = createInstanceConsole({
    instanceId: props.instanceId,
    onMessage: (event) => {
      try {
        const message = JSON.parse(event.data);
        if (message.type === "output" && message.data) {
          terminal?.write(message.data);
        } else if (message.type === "error" && message.data) {
          writeSystemMessage(message.data, "31");
        } else if (message.type === "info" && message.data) {
          writeSystemMessage(message.data);
        }
      } catch {
        if (event.data) {
          terminal?.write(event.data);
        }
      }
    },
    onOpen: () => {
      setConnectionState("connected");
      terminal?.focus();
      nextTick(() => {
        fitAddon?.fit();
        // The backend opens the shell before the WebSocket handshake completes.
        // Send the first rendered size immediately so the container-side TTY
        // does not stay at the connector default width.
        syncTerminalSize(terminal?.cols, terminal?.rows, { force: true });
      });
    },
    onClose: (event) => {
      setConnectionState("disconnected");
      lastSentSize = "";
      if (!event?.wasClean) {
        writeSystemMessage("连接已断开", "33");
      }
    },
    onError: () => {
      setConnectionState("disconnected");
    },
    onReconnect: (count) => {
      setConnectionState("reconnecting");
      writeSystemMessage(`正在重连 (${count}/3)...`, "33");
    },
  });

  wsClient.connect().catch(() => {
    if (!isUnmounted) {
      setConnectionState("disconnected");
    }
  });
}

function closeWebSocket() {
  if (wsClient) {
    wsClient.close();
    wsClient = null;
  }
  lastSentSize = "";
}

function reconnect() {
  closeWebSocket();
  terminal?.reset();
  writeSystemMessage("正在重新连接...", "33");
  connectWebSocket();
}

function clearTerminal() {
  terminal?.clear();
  terminal?.focus();
}

function copySelection() {
  const selection = terminal?.getSelection();
  if (!selection) {
    ElMessage.info("请先选择终端内容");
    return;
  }

  navigator.clipboard
    .writeText(selection)
    .then(() => ElMessage.success("已复制到剪贴板"))
    .catch(() => ElMessage.error("复制失败"));
}

async function pasteToTerminal() {
  try {
    const text = await navigator.clipboard.readText();
    if (text && terminal) {
      terminal.paste(text);
      terminal.focus();
    }
  } catch {
    ElMessage.error("无法访问剪贴板");
  }
}

function toggleSearch() {
  searchVisible.value = !searchVisible.value;
  if (!searchVisible.value) {
    searchAddon?.clearDecorations();
    terminal?.focus();
    return;
  }

  nextTick(() => searchInputRef.value?.focus());
}

function findNext() {
  if (!searchKeyword.value) {
    searchAddon?.clearDecorations();
    return;
  }
  searchAddon?.findNext(searchKeyword.value, {
    caseSensitive: searchCaseSensitive.value,
  });
}

function findPrevious() {
  if (!searchKeyword.value) {
    return;
  }
  searchAddon?.findPrevious(searchKeyword.value, {
    caseSensitive: searchCaseSensitive.value,
  });
}

function toggleFullscreen() {
  if (!document.fullscreenElement) {
    terminalWrapperRef.value?.requestFullscreen?.().catch(() => {
      ElMessage.error("无法进入全屏模式");
    });
    return;
  }
  document.exitFullscreen?.();
}

function handleFullscreenChange() {
  isFullscreen.value = terminalWrapperRef.value === document.fullscreenElement;
  scheduleFit();
}

function handleTerminalKeyDown(event) {
  if (event.type !== "keydown") {
    return true;
  }

  if (event.ctrlKey && event.shiftKey && event.key === "C") {
    event.preventDefault();
    copySelection();
    return false;
  }
  if (event.ctrlKey && event.shiftKey && event.key === "V") {
    event.preventDefault();
    pasteToTerminal();
    return false;
  }
  if (event.ctrlKey && event.key === "f") {
    event.preventDefault();
    toggleSearch();
    return false;
  }
  if (event.ctrlKey && event.key === "l") {
    event.preventDefault();
    clearTerminal();
    return false;
  }
  if (event.key === "F11") {
    event.preventDefault();
    toggleFullscreen();
    return false;
  }
  if (event.key === "Escape" && searchVisible.value) {
    event.preventDefault();
    toggleSearch();
    return false;
  }
  return true;
}

function handleWindowKeyDown(event) {
  if (event.key === "F11" && isFullscreen.value) {
    event.preventDefault();
    toggleFullscreen();
  }
}

onMounted(() => {
  document.addEventListener("fullscreenchange", handleFullscreenChange);
  document.addEventListener("keydown", handleWindowKeyDown);
  nextTick(() => {
    initTerminal();
    connectWebSocket();
  });
});

onBeforeUnmount(() => {
  isUnmounted = true;
  closeWebSocket();
  if (resizeFrame) {
    cancelAnimationFrame(resizeFrame);
    resizeFrame = null;
  }
  resizeObserver?.disconnect();
  resizeObserver = null;
  document.removeEventListener("fullscreenchange", handleFullscreenChange);
  document.removeEventListener("keydown", handleWindowKeyDown);
  if (document.fullscreenElement === terminalWrapperRef.value) {
    document.exitFullscreen?.();
  }
  terminal?.dispose();
  terminal = null;
  fitAddon = null;
  searchAddon = null;
});
</script>

<style lang="scss" scoped>
.instance-console-terminal {
  display: flex;
  flex: 1;
  flex-direction: column;
  min-height: 420px;
  overflow: hidden;
  background: #050b10;
  border: 1px solid rgba(82, 207, 130, 0.24);
  border-radius: 4px;

  &.is-fullscreen {
    min-height: 100vh;
    background: #050b10;
  }
}

.terminal-toolbar {
  display: flex;
  flex-shrink: 0;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  min-height: 42px;
  padding: 7px 10px;
  background: rgba(17, 34, 46, 0.92);
  border-bottom: 1px solid var(--platform-line);
}

.toolbar-status,
.toolbar-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.terminal-size {
  color: var(--platform-text-muted);
  font-family: var(--el-font-family-mono);
  font-size: var(--platform-font-size-xs);
  white-space: nowrap;
}

.terminal-search {
  display: flex;
  flex-shrink: 0;
  align-items: center;
  gap: 10px;
  padding: 8px 10px;
  background: rgba(17, 34, 46, 0.92);
  border-bottom: 1px solid var(--platform-line);

  .search-input {
    width: 300px;
  }
}

.terminal-host {
  flex: 1;
  min-height: 0;
  padding: 8px;
  overflow: hidden;

  :deep(.xterm) {
    height: 100%;
  }

  :deep(.xterm-viewport) {
    scrollbar-color: #394b58 #09151f;
    scrollbar-width: thin;
  }
}

:global(.instance-console-terminal:fullscreen) {
  width: 100vw;
  height: 100vh;
  border: 0;
  border-radius: 0;
}

@media screen and (max-width: 768px) {
  .terminal-toolbar {
    align-items: flex-start;
    flex-direction: column;
  }

  .terminal-search {
    flex-wrap: wrap;

    .search-input {
      width: 100%;
    }
  }
}
</style>
