import { computed, ref, shallowRef, watch } from "vue";
import { getInstanceList, startInstance, stopInstance, restartInstance } from "@/api/instance";
import { getHostList } from "@/api/host";

/**
 * 命令面板的数据与检索（对标 Raycast / GitHub 命令面板 / 1Panel Quick 搜索）。
 *
 * 设计取舍：
 * - 静态命令（导航 + 动作）随组件挂载即可用，不依赖网络；
 * - 业务实体（实例、主机）首次打开面板时才懒加载，失败不阻塞面板可用性；
 * - 检索纯在前端做，一次输入即可命中「导航 / 实例 / 主机 / 动作」四类结果，
 *   与顶栏搜索框（只搜实例名）职责区分：搜索框是「快速定位」，面板是「快速执行」。
 */

const NAVIGATION_COMMANDS = [
  { key: "nav-dashboard", label: "运行总览", hint: "工作台", icon: "Odometer", to: "/workspace/overview", keywords: "dashboard overview 总览 首页" },
  { key: "nav-hosts", label: "主机列表", hint: "资源管理", icon: "Monitor", to: "/resources/hosts/list", keywords: "host server 主机 服务器" },
  { key: "nav-containers", label: "容器列表", hint: "资源管理", icon: "Box", to: "/resources/containers/list", keywords: "container docker 容器" },
  { key: "nav-instances", label: "实例列表", hint: "服务编排", icon: "Grid", to: "/services/instances/list", keywords: "instance service 实例 服务" },
  { key: "nav-server-browser", label: "服务器大厅", hint: "服务编排", icon: "Connection", to: "/services/server-browser", keywords: "server browser connect steam 服务器大厅 连接 直连" },
  { key: "nav-games", label: "游戏目录", hint: "服务编排", icon: "TrendCharts", to: "/services/games/list", keywords: "game 游戏 目录" },
  { key: "nav-tasks", label: "任务中心", hint: "服务编排", icon: "List", to: "/services/tasks/list", keywords: "task job 任务 日志" },
  { key: "nav-store", label: "插件商店", hint: "扩展中心", icon: "ShoppingBag", to: "/extensions/store", keywords: "plugin store 插件 商店 扩展" },
  { key: "nav-settings", label: "系统配置", hint: "系统设置", icon: "Setting", to: "/system/configuration", keywords: "setting system 配置 设置" },
  { key: "nav-accounts", label: "云盘账号", hint: "系统设置", icon: "CreditCard", to: "/system/accounts", keywords: "cloud account 云盘 账号" },
];

const ACTION_COMMANDS = [
  { key: "act-deploy", label: "部署新实例", hint: "动作", icon: "CirclePlus", to: "/services/instances/deploy", keywords: "deploy create 部署 新建 创建" },
  { key: "act-new-host", label: "纳管主机", hint: "动作", icon: "Plus", to: "/resources/hosts/list", keywords: "add host 纳管 添加 主机" },
];

function matchScore(text, keyword) {
  if (!text) return -1;
  const haystack = String(text).toLowerCase();
  if (haystack === keyword) return 100;
  if (haystack.startsWith(keyword)) return 80;
  const index = haystack.indexOf(keyword);
  return index >= 0 ? 60 - Math.min(index, 30) : -1;
}

function scoreCommand(command, keyword) {
  return Math.max(
    matchScore(command.label, keyword),
    matchScore(command.keywords, keyword),
    matchScore(command.hint, keyword)
  );
}

export function useCommandPalette({ onRun } = {}) {
  const visible = ref(false);
  const keyword = ref("");
  const loading = ref(false);
  const instances = shallowRef([]);
  const hosts = shallowRef([]);
  const loaded = ref(false);

  let hotkeyHandler = null;

  async function loadEntities() {
    if (loading.value || loaded.value) return;
    loading.value = true;
    try {
      // 后端分页契约是 current/size；实例列表取一页足够覆盖个人自用的规模
      const [instancePage, hostPage] = await Promise.allSettled([
        getInstanceList({ current: 1, size: 100 }),
        getHostList({ current: 1, size: 100 }),
      ]);
      instances.value =
        instancePage.status === "fulfilled" ? instancePage.value?.records || [] : [];
      hosts.value = hostPage.status === "fulfilled" ? hostPage.value?.records || [] : [];
      // 两个都失败时允许下次打开重试，避免一次网络抖动把面板永久降级成「只有导航」
      loaded.value = instancePage.status === "fulfilled" || hostPage.status === "fulfilled";
    } finally {
      loading.value = false;
    }
  }

  function open() {
    visible.value = true;
    loadEntities();
  }

  function close() {
    visible.value = false;
  }

  function toggle() {
    if (visible.value) close();
    else open();
  }

  watch(visible, (value) => {
    if (!value) keyword.value = "";
  });

  const groups = computed(() => {
    const raw = keyword.value.trim().toLowerCase();
    const result = [];

    if (!raw) {
      result.push({ title: "动作", items: ACTION_COMMANDS.map((c) => ({ ...c, kind: "action" })) });
      result.push({ title: "前往", items: NAVIGATION_COMMANDS.slice(0, 6).map((c) => ({ ...c, kind: "nav" })) });
      return result;
    }

    const navHits = [...ACTION_COMMANDS, ...NAVIGATION_COMMANDS]
      .map((command) => ({ command, score: scoreCommand(command, raw) }))
      .filter((hit) => hit.score >= 0)
      .sort((a, b) => b.score - a.score)
      .slice(0, 8)
      .map((hit) => ({
        ...hit.command,
        kind: hit.command.key.startsWith("act-") ? "action" : "nav",
      }));
    if (navHits.length) result.push({ title: "命令", items: navHits });

    const instanceHits = instances.value
      .map((row) => ({
        row,
        score: Math.max(
          matchScore(row.instanceName || row.name, raw),
          matchScore(row.gameCode, raw),
          matchScore(row.hostName, raw)
        ),
      }))
      .filter((hit) => hit.score >= 0)
      .sort((a, b) => b.score - a.score)
      .slice(0, 8)
      .map((hit) => ({
        key: `instance-${hit.row.id}`,
        kind: "instance",
        label: hit.row.instanceName || hit.row.name || `实例 #${hit.row.id}`,
        hint: [hit.row.gameCode, hit.row.statusDesc || hit.row.status, hit.row.hostName]
          .filter(Boolean)
          .join(" · "),
        icon: "Grid",
        row: hit.row,
      }));
    if (instanceHits.length) result.push({ title: "实例", items: instanceHits });

    const hostHits = hosts.value
      .map((row) => ({
        row,
        score: Math.max(
          matchScore(row.name || row.hostName, raw),
          matchScore(row.hostIp || row.ip, raw)
        ),
      }))
      .filter((hit) => hit.score >= 0)
      .sort((a, b) => b.score - a.score)
      .slice(0, 6)
      .map((hit) => ({
        key: `host-${hit.row.id}`,
        kind: "host",
        label: hit.row.name || hit.row.hostName || `主机 #${hit.row.id}`,
        hint: [hit.row.hostIp || hit.row.ip, hit.row.status === 0 ? "离线" : "在线"]
          .filter(Boolean)
          .join(" · "),
        icon: "Monitor",
        row: hit.row,
      }));
    if (hostHits.length) result.push({ title: "主机", items: hostHits });

    return result;
  });

  const flatItems = computed(() => groups.value.flatMap((group) => group.items));

  /**
   * 执行一项结果。运行器由调用方注入（需要 router / ElMessage / 确认框），
   * 数据侧只负责把「这是什么类型的动作」表达清楚。
   */
  async function run(item) {
    if (!item) return;
    close();
    if (onRun) {
      await onRun(item);
      return;
    }
    if (item.to) {
      const { default: router } = await import("@/router");
      router.push(item.to);
    }
  }

  // Ctrl/Cmd+K 全局唤起；Esc 关闭。页面已有输入框时也允许唤起（命令面板优先级更高）
  function bindHotkey() {
    hotkeyHandler = (event) => {
      const isHotkey =
        (event.ctrlKey || event.metaKey) && event.key.toLowerCase() === "k";
      if (isHotkey) {
        event.preventDefault();
        toggle();
        return;
      }
      if (event.key === "Escape" && visible.value) {
        event.preventDefault();
        close();
      }
    };
    window.addEventListener("keydown", hotkeyHandler);
    return () => window.removeEventListener("keydown", hotkeyHandler);
  }

  return {
    visible,
    keyword,
    loading,
    groups,
    flatItems,
    open,
    close,
    toggle,
    run,
    bindHotkey,
    // 供动作类结果使用
    actions: { startInstance, stopInstance, restartInstance },
  };
}
