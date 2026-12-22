/**
 * useRefreshPolicy —— 页面级自动刷新策略（深模块）
 *
 * 承载的不变量：
 *   1. 间隔唯一来源 —— 所有页面用同一组档位（关闭 / 5s / 15s / 30s / 60s），
 *      并持久化到 localStorage，用户选一次就全局生效。
 *   2. 页面默认值仍可自定义 —— 传 defaultMs，但用户手动选过之后以用户选择为准。
 *   3. 可见性节流 —— 标签页隐藏时停表，回到前台立即补一次再续排。
 *      后台标签页空转轮询是最常见的无谓负载来源。
 *   4. 单个在途 —— 复用 usePolling 的守卫，慢接口下不会叠加请求。
 *
 * @param {() => (void | Promise<void>)} fetcher
 * @param {object} [options]
 * @param {number} [options.defaultMs=30000] 未选择时的默认间隔
 * @param {() => boolean} [options.enabled]  额外门控（如「仅在有运行中实例时轮询」）
 * @returns {{
 *   intervalMs: import('vue').ComputedRef<number>,
 *   options: Array<{label: string, value: number}>,
 *   setInterval: (ms: number) => void,
 *   manualRefresh: () => Promise<void>,
 *   isPolling: import('vue').ComputedRef<boolean>,
 *   lastRefreshedAt: import('vue').Ref<number|null>,
 * }}
 */
import { computed, onBeforeUnmount, onMounted, ref, watch } from "vue";
import { usePolling } from "@/composables/usePolling";

const STORAGE_KEY = "autoRefreshIntervalMs";

// 刷新控件文案：间隔若等于本页默认值，说明用户从未主动选过，标出「默认」以免误解为全局设置
export const DEFAULT_INTERVAL_LABEL = "默认";

export const REFRESH_OPTIONS = [
  { label: "关闭自动刷新", value: 0 },
  { label: "每 5 秒", value: 5000 },
  { label: "每 15 秒", value: 15000 },
  { label: "每 30 秒", value: 30000 },
  { label: "每 1 分钟", value: 60000 },
];

function readStored() {
  const raw = localStorage.getItem(STORAGE_KEY);
  if (raw === null) return null;
  const parsed = Number(raw);
  return Number.isFinite(parsed) && parsed >= 0 ? parsed : null;
}

export function useRefreshPolicy(fetcher, options = {}) {
  const { defaultMs = 30000, enabled = () => true } = options;

  // 已有全局档位时沿用它（用户选过就全局生效）；
  // 没有时用本页 defaultMs 初始化，但不写库 —— 否则第一个访问的页面会把
  // 自己的默认值强行变成全站默认（首页 30s 会把任务页的 5s 顶掉）。
  const storedValue = readStored();
  const intervalMs = ref(storedValue === null ? defaultMs : storedValue);
  const lastRefreshedAt = ref(null);
  const documentVisible = ref(
    typeof document === "undefined" || document.visibilityState !== "hidden",
  );

  function setIntervalMs(ms) {
    intervalMs.value = Number(ms) || 0;
    localStorage.setItem(STORAGE_KEY, String(intervalMs.value));
  }

  // 记录一次成功拉取的时间，供页头「刚刚更新」提示使用
  async function trackedFetcher() {
    await fetcher();
    lastRefreshedAt.value = Date.now();
  }

  // intervalMs 为 0（关闭）时 usePolling 不接受非正数，因此节拍固定传兜底值，
  // 真正的「关闭」由 enabled 门控实现。
  const activeIntervalMs = computed(() =>
    intervalMs.value > 0 ? intervalMs.value : 30000,
  );

  // usePolling 在构造时读取 intervalMs，用户改档位后必须重建轮询器，
  // 否则页面会一直按首次挂载时的节拍跑（这正是改档位「看起来没反应」的根因）。
  const polling = usePolling(trackedFetcher, {
    intervalMs: activeIntervalMs.value,
    enabled: () => intervalMs.value > 0 && documentVisible.value && enabled(),
  });

  watch(activeIntervalMs, (next, prev) => {
    if (next === prev) return;
    polling.restart();
  });

  function handleVisibility() {
    documentVisible.value = document.visibilityState !== "hidden";
  }

  onMounted(() => {
    window.addEventListener("visibilitychange", handleVisibility);
  });
  onBeforeUnmount(() => {
    window.removeEventListener("visibilitychange", handleVisibility);
  });

  return {
    intervalMs: computed(() => intervalMs.value),
    /** true 表示当前间隔来自本页 defaultMs（用户未主动选择） */
    isDefaultInterval: computed(
      () => readStored() === null && intervalMs.value === defaultMs,
    ),
    options: REFRESH_OPTIONS,
    setInterval: setIntervalMs,
    manualRefresh: trackedFetcher,
    isPolling: computed(() => polling.isPolling.value && intervalMs.value > 0),
    lastRefreshedAt,
  };
}
