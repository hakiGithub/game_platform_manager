<template>
  <div class="refresh-control">
    <el-tooltip :content="tooltipText" placement="bottom">
      <el-button
        class="refresh-control__now"
        size="small"
        :loading="refreshing"
        :aria-label="`立即刷新，上次更新：${lastLabel}`"
        @click="handleRefresh"
      >
        <el-icon><Refresh /></el-icon>
      </el-button>
    </el-tooltip>

    <el-select
      class="refresh-control__interval"
      size="small"
      :model-value="intervalMs"
      :aria-label="`自动刷新间隔，当前：${intervalLabel}`"
      @change="handleIntervalChange"
    >
      <template #prefix><el-icon><Timer /></el-icon></template>
      <el-option
        v-for="option in options"
        :key="option.value"
        :label="option.label"
        :value="option.value"
      />
    </el-select>

    <span class="refresh-control__status" :class="{ 'is-idle': !isPolling }">
      {{ statusLabel }}
    </span>
  </div>
</template>

<script setup>
/**
 * RefreshControl —— 页头统一的「刷新」控制条
 *
 * 解决的问题：原先每个页面的自动刷新间隔写死在代码里（5s/10s/30s 混用），
 * 用户既看不到、也改不了。这里把「手动刷新 + 间隔选择 + 当前状态」收成一个组件，
 * 页面只需把 useRefreshPolicy 的返回值透传进来。
 */
import { computed, ref } from "vue";

const props = defineProps({
  intervalMs: { type: Number, required: true },
  options: { type: Array, required: true },
  isPolling: { type: Boolean, default: false },
  /** 当前间隔是否就是本页默认值（用户未主动选择过） */
  isDefaultInterval: { type: Boolean, default: false },
  lastRefreshedAt: { type: Number, default: null },
  /** 页面自己的「手动刷新」，与自动刷新共用同一个 fetcher */
  onRefresh: { type: Function, default: null },
});

const emit = defineEmits(["update:intervalMs"]);

const refreshing = ref(false);

const intervalLabel = computed(() => {
  const base = props.options.find((o) => o.value === props.intervalMs)?.label || "自定义";
  return props.isDefaultInterval && props.intervalMs ? `${base}（默认）` : base;
});

const lastLabel = computed(() => {
  if (!props.lastRefreshedAt) return "尚未更新";
  const seconds = Math.max(0, Math.round((Date.now() - props.lastRefreshedAt) / 1000));
  if (seconds < 5) return "刚刚";
  if (seconds < 60) return `${seconds} 秒前`;
  return `${Math.round(seconds / 60)} 分钟前`;
});

const statusLabel = computed(() => {
  if (!props.intervalMs) return "自动刷新已关闭";
  // 间隔本身已在下拉里显示，这里只说「是否在跑 + 上次何时更新」，避免重复读数字
  const suffix = lastLabel.value === "尚未更新" ? "" : ` · ${lastLabel.value}`;
  return props.isPolling ? `自动刷新中${suffix}` : `自动刷新待命${suffix}`;
});

const tooltipText = computed(() => `立即刷新（${lastLabel.value}）`);

async function handleRefresh() {
  if (!props.onRefresh || refreshing.value) return;
  refreshing.value = true;
  try {
    await props.onRefresh();
  } finally {
    refreshing.value = false;
  }
}

function handleIntervalChange(value) {
  emit("update:intervalMs", value);
}
</script>

<style scoped lang="scss">
.refresh-control {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.refresh-control__interval {
  width: 132px;
}

.refresh-control__status {
  color: var(--el-text-color-secondary);
  font-size: var(--platform-font-size-sm, 12px);
  white-space: nowrap;

  &.is-idle {
    color: var(--el-text-color-placeholder);
  }
}

@media (max-width: 992px) {
  .refresh-control__status {
    display: none;
  }

  .refresh-control__interval {
    width: 112px;
  }
}
</style>
