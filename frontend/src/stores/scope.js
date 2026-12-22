import { defineStore } from "pinia";
import { ref, computed } from "vue";

const STORAGE_KEY = "activeHostId";

/**
 * 全局当前作用域（对标 1Panel 的「节点」、K8s Dashboard 的 context 切换器）。
 *
 * 设计动机：多主机运维后台最常见的误操作是"以为在 A 主机上操作，实际落在 B"。
 * 因此把"当前操作对象"提升为常驻可见的全局状态，并在高危操作确认框里回显它。
 *
 * 语义约定：
 * - hostId 为 null 表示「全部主机」（不限制范围），列表页照常显示全部数据。
 * - 选定主机后，列表页只读地展示该主机的资源，创建类操作默认预填该主机。
 */
export const useScopeStore = defineStore("scope", () => {
  const stored = Number(localStorage.getItem(STORAGE_KEY));
  const activeHostId = ref(Number.isFinite(stored) && stored > 0 ? stored : null);
  const activeHostName = ref(localStorage.getItem("activeHostName") || "");

  const hasActiveHost = computed(() => activeHostId.value !== null);

  const label = computed(() => activeHostName.value || (hasActiveHost.value ? `主机 #${activeHostId.value}` : "全部主机"));

  function setActiveHost(host) {
    if (!host || host.id === undefined || host.id === null) {
      clearActiveHost();
      return;
    }
    activeHostId.value = Number(host.id);
    activeHostName.value = host.name || host.hostName || host.ip || "";
    localStorage.setItem(STORAGE_KEY, String(activeHostId.value));
    localStorage.setItem("activeHostName", activeHostName.value);
  }

  function clearActiveHost() {
    activeHostId.value = null;
    activeHostName.value = "";
    localStorage.removeItem(STORAGE_KEY);
    localStorage.removeItem("activeHostName");
  }

  /**
   * 高危操作确认文案的作用域前缀。
   * 操作对象是某个实例/容器时传它的名称，让用户在确认框里同时看到
   * "在哪台机器上" 和 "动的是谁"。
   */
  function scopePrefix(targetName) {
    const scope = hasActiveHost.value ? `当前节点：${label.value}` : "当前节点：全部主机（未限定）";
    return targetName ? `${scope}\n操作对象：${targetName}` : scope;
  }

  return {
    activeHostId,
    activeHostName,
    hasActiveHost,
    label,
    setActiveHost,
    clearActiveHost,
    scopePrefix,
  };
});
