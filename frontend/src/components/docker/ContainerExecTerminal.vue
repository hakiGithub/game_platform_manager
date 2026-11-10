<template>
  <div ref="wrapperRef" class="container-exec-terminal">
    <div class="terminal-toolbar">
      <el-tag :type="connected ? 'success' : 'danger'" size="small" effect="dark">
        {{ connected ? "已连接" : "未连接" }}
      </el-tag>
      <span class="terminal-size">{{ terminalSizeLabel }}</span>
      <el-button-group>
        <el-button size="small" title="清屏" @click="clearTerminal">
          <el-icon><Delete /></el-icon>
        </el-button>
        <el-button size="small" :disabled="connected" title="重新连接" @click="connect">
          <el-icon><RefreshRight /></el-icon>
        </el-button>
      </el-button-group>
    </div>
    <div ref="terminalRef" class="terminal-body" />
  </div>
</template>

<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from "vue";
import { Delete, RefreshRight } from "@element-plus/icons-vue";
import { Terminal } from "xterm";
import { FitAddon } from "xterm-addon-fit";
import "xterm/css/xterm.css";
import { createContainerExec } from "@/utils/websocket";
import { nightOpsTerminalTheme } from "@/utils/terminalTheme";

const props = defineProps({
  hostId: { type: [String, Number], required: true },
  containerId: { type: String, required: true },
});

const wrapperRef = ref(null);
const terminalRef = ref(null);
const connected = ref(false);
const terminalSize = ref({ cols: 0, rows: 0 });

let terminal = null;
let fitAddon = null;
let wsClient = null;
let resizeObserver = null;
let isUnmounted = false;

const terminalSizeLabel = computed(() => {
  const { cols, rows } = terminalSize.value;
  return cols && rows ? `${cols} x ${rows}` : "-- x --";
});

function writeSystem(message, color = "90") {
  terminal?.writeln(`\r\n\x1b[${color}m[系统] ${message}\x1b[0m`);
}

function clearTerminal() {
  terminal?.clear();
}

function initTerminal() {
  if (!terminalRef.value || terminal) return;

  terminal = new Terminal({
    fontSize: 14,
    fontFamily: 'Consolas, "Courier New", monospace, "Microsoft YaHei"',
    theme: nightOpsTerminalTheme,
    cursorBlink: true,
    scrollback: 5000,
  });
  fitAddon = new FitAddon();
  terminal.loadAddon(fitAddon);
  terminal.open(terminalRef.value);
  terminal.focus();

  // 后端 exec 通道接受 input 与 command 两种方言，这里用 input（逐键）
  terminal.onData((data) => {
    if (wsClient?.isConnected()) {
      wsClient.send({ type: "input", data });
    }
  });

  terminal.onResize(({ cols, rows }) => {
    terminalSize.value = { cols, rows };
    if (wsClient?.isConnected()) {
      wsClient.send({ type: "resize", cols, rows });
    }
  });

  resizeObserver = new ResizeObserver(() => {
    fitAddon?.fit();
  });
  resizeObserver.observe(wrapperRef.value);
}

function closeSocket() {
  wsClient?.close();
  wsClient = null;
  connected.value = false;
}

function connect() {
  closeSocket();
  if (isUnmounted) return;

  connected.value = false;
  terminal?.focus();

  wsClient = createContainerExec({
    hostId: props.hostId,
    containerId: props.containerId,
    onOpen: () => {
      connected.value = true;
      terminal?.focus();
      nextTick(() => {
        fitAddon?.fit();
        const { cols, rows } = terminalSize.value;
        if (cols && rows) {
          wsClient?.send({ type: "resize", cols, rows });
        }
      });
    },
    onMessage: (event) => {
      try {
        const message = JSON.parse(event.data);
        if (message.type === "output" && message.data) {
          terminal?.write(message.data);
        } else if (message.type === "error" && message.data) {
          writeSystem(message.data, "31");
        }
      } catch {
        if (event.data) terminal?.write(event.data);
      }
    },
    onClose: () => {
      connected.value = false;
    },
    onError: () => {
      connected.value = false;
      writeSystem("终端连接失败", "31");
    },
  });

  wsClient.connect().catch(() => {
    connected.value = false;
    writeSystem("终端连接失败", "31");
  });
}

onMounted(() => {
  initTerminal();
  connect();
});

onBeforeUnmount(() => {
  isUnmounted = true;
  resizeObserver?.disconnect();
  resizeObserver = null;
  closeSocket();
  terminal?.dispose();
  terminal = null;
});
</script>

<style scoped>
.container-exec-terminal {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 420px;
  background: #1e1e1e;
  border-radius: 4px;
  overflow: hidden;
}

.terminal-toolbar {
  display: flex;
  align-items: center;
  gap: 12px;
  padding: 6px 10px;
  background: #252526;
  border-bottom: 1px solid #333;
}

.terminal-size {
  font-size: 12px;
  color: #888;
  font-family: monospace;
}

.terminal-toolbar .el-button-group {
  margin-left: auto;
}

.terminal-body {
  flex: 1;
  padding: 8px;
  min-height: 0;
}
</style>
