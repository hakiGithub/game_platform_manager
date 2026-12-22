<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from "vue";
import { useRouter } from "vue-router";
import { ElMessage } from "element-plus";
import { useCommandPalette } from "@/composables/useCommandPalette";

const router = useRouter();

const {
  visible,
  keyword,
  loading,
  groups,
  flatItems,
  open,
  close,
  run,
  bindHotkey,
} = useCommandPalette({ onRun: execute });

const listRef = ref(null);
const activeIndex = ref(0);

async function execute(item) {
  if (item.kind === "instance") {
    router.push(`/services/instances/detail/${item.row.id}`);
  } else if (item.kind === "host") {
    router.push(`/resources/hosts/detail/${item.row.id}`);
  } else if (item.to) {
    router.push(item.to);
  } else {
    ElMessage.warning("该操作暂未绑定目标");
  }
}

// 高亮项跟随分组顺序，保证「回车即执行顶栏第一条」
const activeItem = computed(() => flatItems.value[activeIndex.value] || null);

watch(flatItems, () => {
  activeIndex.value = 0;
});

watch(visible, async (value) => {
  if (!value) return;
  // el-dialog 打开时会把焦点抢到对话框容器上，且这个动作发生在 nextTick 之后，
  // 所以这里分两拍抢焦点：先等对话框完成 focus-trap，再把焦点交给搜索框。
  await nextTick();
  document.getElementById("cmdk-input")?.focus();
  setTimeout(() => {
    if (visible.value) document.getElementById("cmdk-input")?.focus();
  }, 60);
});

function move(delta) {
  const total = flatItems.value.length;
  if (!total) return;
  activeIndex.value = (activeIndex.value + delta + total) % total;
  nextTick(() => {
    const list = listRef.value;
    const node = list?.querySelector?.(".cmdk-item.is-active");
    node?.scrollIntoView?.({ block: "nearest" });
  });
}

function handleKeydown(event) {
  if (event.key === "ArrowDown") {
    event.preventDefault();
    move(1);
  } else if (event.key === "ArrowUp") {
    event.preventDefault();
    move(-1);
  } else if (event.key === "Enter") {
    event.preventDefault();
    run(activeItem.value);
  } else if (event.key === "Escape") {
    event.preventDefault();
    close();
  }
}

let unbind = null;
let unbindOpenEvent = null;
onMounted(() => {
  unbind = bindHotkey();
  // 顶栏「命令」按钮通过自定义事件唤起，避免 Header 反向依赖本组件
  const handleOpenEvent = () => open();
  window.addEventListener("open-command-palette", handleOpenEvent);
  unbindOpenEvent = () => window.removeEventListener("open-command-palette", handleOpenEvent);
});
onBeforeUnmount(() => {
  unbind?.();
  unbindOpenEvent?.();
});

// 供顶栏搜索框点击复用
defineExpose({ open: () => (visible.value = true) });

const itemIndex = (item) => flatItems.value.indexOf(item);
</script>

<template>
  <el-dialog
    v-model="visible"
    class="cmdk"
    width="640px"
    top="12vh"
    :show-close="false"
    append-to-body
    :close-on-click-modal="true"
    aria-label="命令面板"
  >
    <template #header>
      <div class="cmdk-search">
        <el-icon class="cmdk-search__icon"><Search /></el-icon>
        <input
          id="cmdk-input"
          autofocus
          v-model="keyword"
          class="cmdk-search__input"
          role="combobox"
          aria-expanded="true"
          aria-controls="cmdk-list"
          aria-autocomplete="list"
          placeholder="搜索命令、实例或主机…"
          @keydown="handleKeydown"
        />
        <span v-if="loading" class="cmdk-search__hint">加载中…</span>
        <kbd v-else class="cmdk-search__kbd">ESC</kbd>
      </div>
    </template>

    <div id="cmdk-list" ref="listRef" class="cmdk-list" role="listbox">
      <div v-if="!flatItems.length" class="cmdk-empty">
        <el-icon><Search /></el-icon>
        <p>{{ keyword ? `没有匹配「${keyword}」的结果` : "输入关键字开始搜索" }}</p>
        <small>可搜索：页面导航、部署动作、实例名称、主机名称或 IP</small>
      </div>

      <template v-for="group in groups" :key="group.title">
        <div class="cmdk-group-label">{{ group.title }}</div>
        <button
          v-for="item in group.items"
          :key="item.key"
          type="button"
          role="option"
          :aria-selected="itemIndex(item) === activeIndex"
          class="cmdk-item"
          :class="{ 'is-active': itemIndex(item) === activeIndex }"
          @mouseenter="activeIndex = itemIndex(item)"
          @click="run(item)"
        >
          <el-icon class="cmdk-item__icon"><component :is="item.icon" /></el-icon>
          <span class="cmdk-item__label">{{ item.label }}</span>
          <span class="cmdk-item__hint">{{ item.hint }}</span>
          <span v-if="itemIndex(item) === activeIndex" class="cmdk-item__enter">↵</span>
        </button>
      </template>
    </div>

    <template #footer>
      <div class="cmdk-footer">
        <span><kbd>↑</kbd><kbd>↓</kbd> 选择</span>
        <span><kbd>↵</kbd> 执行</span>
        <span><kbd>esc</kbd> 关闭</span>
      </div>
    </template>
  </el-dialog>
</template>

<style lang="scss" scoped>
.cmdk {
  :deep(.el-dialog) {
    padding: 0;
    overflow: hidden;
    background: var(--platform-surface-2);
    border: 1px solid var(--platform-line);
    border-radius: 12px;
    box-shadow: 0 24px 64px rgba(2, 10, 16, 0.55);
  }

  :deep(.el-dialog__header) {
    margin: 0;
    padding: 0;
  }

  :deep(.el-dialog__body) {
    padding: 0;
  }

  :deep(.el-dialog__footer) {
    padding: 0;
  }
}

.cmdk-search {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 14px 16px;
  border-bottom: 1px solid var(--platform-line);
}

.cmdk-search__icon {
  color: var(--el-text-color-secondary);
}

.cmdk-search__input {
  flex: 1;
  min-width: 0;
  color: var(--el-text-color-primary);
  font-size: 15px;
  background: transparent;
  border: 0;
  outline: none;

  &::placeholder {
    color: var(--el-text-color-disabled);
  }
}

.cmdk-search__hint {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.cmdk-search__kbd,
.cmdk-footer kbd {
  padding: 1px 6px;
  color: var(--el-text-color-secondary);
  font-family: var(--el-font-family-mono);
  font-size: 10px;
  border: 1px solid var(--platform-line);
  border-radius: 4px;
}

.cmdk-list {
  max-height: 52vh;
  padding: 8px;
  overflow-y: auto;
}

.cmdk-group-label {
  padding: 8px 10px 4px;
  color: var(--el-text-color-disabled);
  font-family: var(--el-font-family-mono);
  font-size: 10px;
  letter-spacing: 0.1em;
  text-transform: uppercase;
}

.cmdk-item {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  padding: 9px 10px;
  color: var(--el-text-color-primary);
  text-align: left;
  background: transparent;
  border: 0;
  border-radius: 7px;
  cursor: pointer;

  &.is-active {
    background: var(--platform-bg-hover);
  }
}

.cmdk-item__icon {
  color: var(--platform-cyan);
}

.cmdk-item__label {
  flex-shrink: 0;
  font-size: 13px;
}

.cmdk-item__hint {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  color: var(--el-text-color-secondary);
  font-size: 11px;
  text-align: right;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.cmdk-item__enter {
  color: var(--el-text-color-disabled);
  font-family: var(--el-font-family-mono);
  font-size: 11px;
}

.cmdk-empty {
  padding: 32px 16px;
  color: var(--el-text-color-secondary);
  text-align: center;

  p {
    margin: 8px 0 4px;
    font-size: 13px;
  }

  small {
    color: var(--el-text-color-disabled);
    font-size: 11px;
  }
}

.cmdk-footer {
  display: flex;
  gap: 16px;
  padding: 8px 16px;
  color: var(--el-text-color-disabled);
  font-size: 11px;
  border-top: 1px solid var(--platform-line);

  span {
    display: inline-flex;
    align-items: center;
    gap: 3px;
  }
}
</style>
