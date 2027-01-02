<script setup>
import { ref, computed, watch, onMounted, nextTick } from "vue";
import { useRoute, useRouter } from "vue-router";
import { getPluginList, getPluginManifestByPluginId } from "@/api/plugin";
import { sendPluginNavigate } from "@/plugins/communication/pluginCommunication";
import { generateWujieAppName } from "@/plugins/wujie/apps.config";
import { useUserStore } from "@/stores/user";
// 宿主主导航图标（运行总览 / 主机资源 / … / 系统设置）统一使用内置 SVG 图标集，
// 不再混用 Element Plus 的实心与线框图标；插件入口仍使用游戏图标。
import SidebarNavIcon from "@/components/SidebarNavIcon.vue";
// 9 个游戏插件统一使用宿主内置的 256×256 高清图标；未收录的插件仍使用
// manifest.icon，宿主图标加载失败时也会回退到 manifest.icon。
import { hostPluginIconUrl } from "@/utils/pluginIcons";

defineProps({
  collapsed: {
    type: Boolean,
    default: false,
  },
});

const route = useRoute();
const router = useRouter();
const userStore = useUserStore();

const workspaceMenuItems = [
  {
    index: "/workspace/overview",
    icon: "overview",
    iconKind: "nav",
    title: "运行总览",
  },
];

const resourceMenuItems = [
  {
    index: "/resources/hosts",
    icon: "hosts",
    iconKind: "nav",
    title: "主机资源",
    children: [{ index: "/resources/hosts/list", title: "主机列表" }],
  },
  {
    index: "/resources/containers",
    icon: "containers",
    iconKind: "nav",
    title: "容器资源",
    children: [{ index: "/resources/containers/list", title: "容器列表" }],
  },
];

const serviceMenuItems = [
  {
    index: "/services/instances",
    icon: "instances",
    iconKind: "nav",
    title: "实例服务",
    children: [{ index: "/services/instances/list", title: "实例列表" }],
  },
  {
    index: "/services/server-browser",
    icon: "servers",
    iconKind: "nav",
    title: "服务器大厅",
  },
  {
    index: "/services/games",
    icon: "games",
    iconKind: "nav",
    title: "游戏目录",
    children: [{ index: "/services/games/list", title: "游戏列表" }],
  },
  {
    index: "/services/tasks",
    icon: "tasks",
    iconKind: "nav",
    title: "任务中心",
    children: [{ index: "/services/tasks/list", title: "任务列表" }],
  },
];

// 扩展中心只保留插件商店与各游戏插件入口；“插件扩展台”页面仍保留路由以兼容
// 直接链接，但不再占用侧边栏菜单。
const staticExtensionMenuItems = [
  {
    index: "/extensions/store",
    icon: "store",
    iconKind: "nav",
    title: "插件商店",
  },
];

const systemMenuItems = computed(() => [
  {
    index: "/system",
    icon: "settings",
    iconKind: "nav",
    title: "系统设置",
    children: [
      { index: "/system/configuration", title: "系统配置" },
      ...(userStore.isAdmin ? [{ index: "/system/accounts", title: "云盘账号" }] : []),
    ],
  },
]);

const pluginMenuItems = ref([]);

const extensionMenuItems = computed(() => [
  ...staticExtensionMenuItems,
  ...pluginMenuItems.value,
]);

const menuSections = computed(() => [
  { key: "workspace", label: "工作台", items: workspaceMenuItems },
  { key: "resources", label: "资源管理", items: resourceMenuItems },
  { key: "services", label: "服务编排", items: serviceMenuItems },
  { key: "extensions", label: "扩展中心", items: extensionMenuItems.value },
  { key: "system", label: "平台设置", items: systemMenuItems.value },
]);

const activeMenu = computed(() => {
  if (route.path.startsWith("/extensions/app/")) {
    // 路径分段（去空段）：["extensions", "app", gameCode, ...menuPath]
    const parts = route.path.split("/").filter(Boolean);
    const gameCode = parts[2];
    // 返回叶子完整路径（如 /extensions/app/l4d2/server-config），
    // 菜单树按叶子 index 精确高亮；空 menuPath 时归一为 dashboard
    return parts.length >= 4
      ? route.path
      : `/extensions/app/${gameCode}/dashboard`;
  }
  return route.meta?.navPath || route.path;
});

// 菜单节点索引：index（el-menu index）→ 节点（含 parentIndex 祖先链）
const menuNodeMap = ref(new Map());

/**
 * 由叶子 index 求其全部祖先 sub-menu index（组 → 插件根），
 * 用于 default-openeds 与路由变化后的 open() 展开
 */
function ancestorIndexes(leafIndex) {
  const chain = [];
  let node = menuNodeMap.value.get(leafIndex);
  while (node?.parentIndex) {
    chain.push(node.parentIndex);
    node = menuNodeMap.value.get(node.parentIndex);
  }
  return chain;
}

const menuRef = ref(null);

// Element Plus 仅在挂载时读取 default-openeds；路由或菜单树变化后
// 需改用 open() 展开当前激活叶子的祖先（深链进入/切插件时分组自动展开）
watch(
  [activeMenu, menuNodeMap],
  ([idx]) => {
    if (!idx || !idx.startsWith("/extensions/app/")) return;
    nextTick(() => {
      for (const ancestor of ancestorIndexes(idx)) {
        menuRef.value?.open?.(ancestor);
      }
    });
  },
  { immediate: true }
);

const defaultOpeneds = computed(() => {
  const matchedPaths = route.matched
    .map((item) => item.path)
    .filter((path) => path && path !== route.path);
  if (route.path.startsWith("/extensions/app/")) {
    // 游戏级 + 组级 sub-menu 展开（Element Plus 只对 sub-menu index 生效）
    matchedPaths.push(...ancestorIndexes(activeMenu.value));
  }
  return [...new Set(matchedPaths)];
});


/**
 * 插件菜单建树：扁平声明（含 parent 引用）→ 二级嵌套（组 → 叶子）。
 * 组节点（有 children）渲染为 el-sub-menu，叶子渲染为 el-menu-item。
 * 每层按 order 升序排序；parent 指向不存在的 path 时防御性落到根并告警。
 */
function buildMenuTree(backendMenus, gameCode) {
  const gameRootIndex = `/extensions/app/${gameCode}`;
  const menuMap = new Map();
  for (const menu of backendMenus || []) {
    menuMap.set(menu.path, {
      index: `${gameRootIndex}${menu.path}`,
      // 有 parent 的节点父级是对应组，无 parent 的顶层节点父级是插件根 sub-menu
      parentIndex: menu.parent ? `${gameRootIndex}${menu.parent}` : gameRootIndex,
      title: menu.title,
      icon: menu.icon,
      order: menu.order || 0,
      parent: menu.parent,
      children: [],
    });
  }

  const roots = [];
  for (const node of menuMap.values()) {
    if (node.parent && menuMap.has(node.parent)) {
      menuMap.get(node.parent).children.push(node);
    } else {
      if (node.parent) {
        console.warn(`[Sidebar] 插件菜单 parent 指向不存在的路径: ${node.parent} -> ${node.index}`);
      }
      roots.push(node);
    }
  }

  const sortByOrder = (nodes) =>
    nodes.sort((a, b) => (a.order || 0) - (b.order || 0));
  sortByOrder(roots);
  for (const node of menuMap.values()) {
    if (node.children.length) sortByOrder(node.children);
  }

  // 累积到全局节点索引（多插件并存），供祖先展开计算
  const nextMap = new Map(menuNodeMap.value);
  for (const node of menuMap.values()) {
    nextMap.set(node.index, node);
  }
  menuNodeMap.value = nextMap;

  return roots;
}

async function loadPluginMenus() {
  try {
    const plugins = await getPluginList();
    const runningPlugins = (plugins || []).filter((plugin) => plugin.running);
    const menus = [];

    for (const plugin of runningPlugins) {
      try {
        // 按 pluginId 查询（gameCode 与 pluginId 可能不一致，如 dnf_tw / plugin-dnf-tw）
        const manifest = await getPluginManifestByPluginId(plugin.pluginId);
        const gameCode = manifest?.gameCode;
        if (!gameCode) continue;

        const backendMenus = manifest?.frontend?.menus || [];
        // 按 parent 建树（插件菜单声明支持二级分组，parent 指向分组父节点 path）
        const children = buildMenuTree(backendMenus, gameCode);
        const hostIcon = hostPluginIconUrl(gameCode);
        const manifestIcon = manifest?.icon || "";
        const icon = hostIcon || manifestIcon;

        menus.push({
          index: `/extensions/app/${gameCode}`,
          // 插件入口图标：优先使用宿主内置的高清游戏图标；未收录的 gameCode
          // 使用插件自己的 manifest.icon；两者都不可用时回退 Compass。
          icon: icon || "Compass",
          iconIsImage: Boolean(icon),
          // 宿主图标加载失败时回退到插件自带图标（若有），再失败回退 Compass。
          fallbackIcon: hostIcon ? manifestIcon : "",
          title: plugin.pluginName || manifest?.gameName || gameCode,
          children: children.length
            ? children
            : [{ index: `/extensions/app/${gameCode}/dashboard`, title: "仪表盘" }],
        });
      } catch (error) {
        console.error(`Failed to load manifest for ${plugin.pluginId}:`, error);
      }
    }

    pluginMenuItems.value = menus;
  } catch (error) {
    console.error("Failed to load plugin menus:", error);
  }
}

/**
 * 图标加载失败时避免出现裂图：宿主图标失败先回退到插件自带图标，
 * 两者都不可用（或该插件没有自带图标）时再回退为 Compass。
 */
function handlePluginIconError(item) {
  if (!item) return;
  if (item.fallbackIcon && item.icon !== item.fallbackIcon) {
    item.icon = item.fallbackIcon;
    return;
  }
  item.iconIsImage = false;
  item.icon = "Compass";
}

function handleSelect(index) {
  if (index.startsWith("/extensions/app/")) {
    // 路径结构 /extensions/app/{gameCode}/...，第 4 段为 gameCode
    const currentGameCode = route.path.startsWith("/extensions/app/")
      ? route.path.split("/")[3]
      : null;
    const targetGameCode = index.split("/")[3];
    // 同插件内切换菜单：保留已选实例（instanceId 等 query）
    // 跨插件切换：实例按 gameCode 隔离，不携带旧 instanceId（由目标插件自行选择实例）
    if (currentGameCode && targetGameCode && currentGameCode === targetGameCode) {
      router.push({ path: index, query: route.query }).catch(() => {});
    } else {
      router.push(index).catch(() => {});
    }
    // 已存活的子应用跟随内部导航（URL 未变化/重复点击时 key 不触发，需兜底下发）
    const subPath = index.slice(`/extensions/app/${targetGameCode}`.length);
    if (subPath) {
      sendPluginNavigate(generateWujieAppName(targetGameCode), subPath);
    }
    return;
  }
  router.push(index).catch(() => {});
}

onMounted(loadPluginMenus);
</script>

<template>
  <aside class="sidebar" :class="{ 'is-collapsed': collapsed }">
    <div class="sidebar-logo">
      <div class="logo-mark"><el-icon :size="22"><Monitor /></el-icon></div>
      <div class="logo-copy">
        <span class="logo-text">游戏服务器管理</span>
        <span class="logo-meta">NIGHT OPS · 1.0</span>
      </div>
    </div>

    <el-scrollbar class="sidebar-menu-wrapper">
      <el-menu
        ref="menuRef"
        class="sidebar-menu"
        :default-active="activeMenu"
        :default-openeds="defaultOpeneds"
        :collapse="collapsed"
        :collapse-transition="false"
        background-color="transparent"
        text-color="var(--el-text-color-secondary)"
        active-text-color="var(--platform-cyan)"
        @select="handleSelect"
      >
        <div v-for="section in menuSections" :key="section.key" class="menu-section">
          <div class="menu-section-label">{{ section.label }}</div>

          <template v-for="item in section.items" :key="item.index">
            <el-sub-menu v-if="item.children" :index="item.index">
              <template #title>
                <el-icon v-if="item.iconIsImage" class="plugin-entry-icon">
                  <img :src="item.icon" alt="" @error="handlePluginIconError(item)" />
                </el-icon>
                <el-icon v-else-if="item.iconKind === 'nav'" class="sidebar-nav-icon-wrap">
                  <SidebarNavIcon :name="item.icon" />
                </el-icon>
                <el-icon v-else><component :is="item.icon" /></el-icon>
                <span>{{ item.title }}</span>
              </template>
              <!-- 二级嵌套：插件分组（组 → 叶子） -->
              <template v-for="child in item.children" :key="child.index">
                <el-sub-menu v-if="child.children && child.children.length" :index="child.index">
                  <template #title>
                    <el-icon><component :is="child.icon" /></el-icon>
                    <span>{{ child.title }}</span>
                  </template>
                  <el-menu-item v-for="leaf in child.children" :key="leaf.index" :index="leaf.index">
                    <el-icon v-if="leaf.icon"><component :is="leaf.icon" /></el-icon>
                    <template #title>{{ leaf.title }}</template>
                  </el-menu-item>
                </el-sub-menu>
                <el-menu-item v-else :index="child.index">
                  <el-icon v-if="child.icon"><component :is="child.icon" /></el-icon>
                  <template #title>{{ child.title }}</template>
                </el-menu-item>
              </template>
            </el-sub-menu>

            <el-menu-item v-else :index="item.index">
              <el-icon v-if="item.iconKind === 'nav'" class="sidebar-nav-icon-wrap">
                <SidebarNavIcon :name="item.icon" />
              </el-icon>
              <el-icon v-else><component :is="item.icon" /></el-icon>
              <template #title>{{ item.title }}</template>
            </el-menu-item>
          </template>
        </div>
      </el-menu>
    </el-scrollbar>

  </aside>
</template>

<style lang="scss" scoped>
.sidebar {
  position: fixed;
  top: 0;
  left: 0;
  z-index: 1001;
  display: flex;
  flex-direction: column;
  width: var(--sidebar-width);
  height: 100vh;
  color: var(--el-text-color-primary);
  background: linear-gradient(180deg, #0c1d2a 0%, #0a1824 100%);
  border-right: 1px solid var(--platform-line);
  transition: width var(--transition-duration);
  overflow: hidden;

  &.is-collapsed {
    width: var(--sidebar-collapsed-width);

    .sidebar-logo {
      justify-content: center;
      padding: 0;
    }

    .logo-copy {
      display: none;
    }

    .sidebar-menu-wrapper {
      padding: 10px 0 0;
    }

    .menu-section {
      display: flex;
      flex-direction: column;
      align-items: center;
      margin-bottom: 8px;
      padding-bottom: 8px;
      border-bottom: 1px solid rgba(38, 56, 71, 0.72);
    }

    .menu-section:last-child {
      margin-bottom: 0;
      border-bottom: 0;
    }

    .menu-section-label {
      display: none;
    }
  }
}

.sidebar-logo {
  display: flex;
  flex: 0 0 var(--header-height);
  align-items: center;
  gap: 12px;
  height: var(--header-height);
  padding: 0 18px;
  background: var(--platform-topbar);
  border-bottom: 1px solid var(--platform-line);
  white-space: nowrap;
}

.logo-mark {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex: 0 0 32px;
  width: 32px;
  height: 32px;
  color: var(--platform-cyan);
  background: rgba(39, 181, 243, 0.1);
  border: 1px solid rgba(39, 181, 243, 0.36);
  border-radius: 8px;
}

.logo-copy {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: 3px;
}

.logo-text {
  color: var(--el-text-color-primary);
  font-size: 15px;
  font-weight: 700;
  letter-spacing: 0.01em;
}

.logo-meta,
.footer-user-role {
  color: var(--el-text-color-placeholder);
  font-family: var(--el-font-family-mono);
  font-size: 10px;
  letter-spacing: 0.14em;
}

.sidebar-menu-wrapper {
  flex: 1 1 auto;
  min-height: 0;
  height: auto;
  padding: 14px 8px 0;
  overflow-x: hidden;
  overscroll-behavior-x: none;
}

:deep(.sidebar-menu-wrapper .el-scrollbar__wrap) {
  height: 100%;
  overflow-x: hidden !important;
  overscroll-behavior-x: none;
}

:deep(.sidebar-menu-wrapper .el-scrollbar__view) {
  min-height: 100%;
  overflow-x: hidden;
}

.sidebar-menu {
  width: 100%;
  border-right: 0;
}

.menu-section {
  margin-bottom: 12px;
}

.menu-section-label {
  padding: 0 14px 7px;
  color: var(--el-text-color-placeholder);
  font-family: var(--el-font-family-mono);
  font-size: 10px;
  font-weight: 600;
  letter-spacing: 0.16em;
  line-height: 18px;
  text-transform: uppercase;
}

:deep(.el-menu-item),
:deep(.el-sub-menu__title) {
  height: 40px;
  margin: 2px 0;
  border: 1px solid transparent;
  border-radius: 6px;
  line-height: 40px;
  transition: color var(--transition-duration-fast), background var(--transition-duration-fast), border-color var(--transition-duration-fast);
}

/* 插件入口图标：用插件自己的游戏图标（<img>），与 Element 图标视觉尺寸对齐 */
:deep(.plugin-entry-icon) {
  overflow: visible;
}

/* 宿主主导航图标：统一 20px，与 20px 插件入口图标视觉对齐；
   Element 菜单图标盒宽 24px、默认字号 18px，这里只把字号提到 20px 让 1em 的 SVG 居中放大。 */
:deep(.el-icon.sidebar-nav-icon-wrap) {
  font-size: 20px;
}

:deep(.plugin-entry-icon img) {
  display: block;
  width: 20px;
  height: 20px;
  border-radius: 5px;
  object-fit: cover;
}

:deep(.el-menu-item:hover),
:deep(.el-sub-menu__title:hover) {
  color: var(--el-text-color-primary) !important;
  background: rgba(39, 181, 243, 0.08) !important;
  border-color: rgba(39, 181, 243, 0.14);
}

:deep(.el-menu-item.is-active) {
  color: var(--platform-cyan) !important;
  background: linear-gradient(90deg, rgba(39, 181, 243, 0.18), rgba(39, 181, 243, 0.06)) !important;
  border-color: rgba(39, 181, 243, 0.24);
  box-shadow: inset 2px 0 0 var(--platform-cyan);
}

:deep(.el-sub-menu.is-active > .el-sub-menu__title) {
  /* 祖先只表达展开链路，选中语义只属于唯一叶子。 */
  color: var(--el-text-color-regular) !important;
  background: transparent !important;
  border-color: transparent !important;
  box-shadow: none;
}

:deep(.el-sub-menu.is-active .el-sub-menu__title) {
  /* Element Plus 的活跃祖先后代规则会向非活跃子分组传播底边。 */
  border-bottom-color: transparent !important;
}

:deep(.el-sub-menu.is-active > .el-sub-menu__title:hover) {
  background: rgba(39, 181, 243, 0.08) !important;
  border-color: rgba(39, 181, 243, 0.14);
}

:deep(.el-sub-menu .el-menu) {
  background: rgba(4, 13, 21, 0.25) !important;
}

:deep(.el-sub-menu .el-menu-item) {
  min-width: 0;
  padding-left: 50px !important;
  color: var(--el-text-color-secondary);
}

:deep(.el-menu--collapse) {
  width: 100%;
}

:deep(.el-menu--collapse .menu-section-label) {
  display: none;
}

.sidebar.is-collapsed {
  :deep(.el-menu--collapse .el-menu-item),
  :deep(.el-menu--collapse .el-sub-menu),
  :deep(.el-menu--collapse .el-sub-menu__title) {
    width: 44px;
    min-width: 44px;
    height: 40px;
    margin: 2px auto;
    padding: 0 !important;
    border-radius: 8px;
    line-height: 40px;
  }

  :deep(.el-menu--collapse .el-menu-item),
  :deep(.el-menu--collapse .el-sub-menu__title) {
    justify-content: center;
  }

  :deep(.el-menu--collapse .el-menu-tooltip__trigger) {
    width: 100%;
    padding: 0 !important;
    justify-content: center;
  }

  :deep(.el-menu--collapse .el-menu-item .el-icon),
  :deep(.el-menu--collapse .el-sub-menu__title .el-icon) {
    margin: 0;
  }

  :deep(.el-menu--collapse .el-sub-menu__icon-arrow) {
    display: none;
  }

  :deep(.el-menu--collapse .el-sub-menu__title > span) {
    display: none;
  }

  :deep(.el-menu--collapse .el-sub-menu__title) {
    overflow: hidden;
  }

  :deep(.el-menu--collapse .el-menu-item.is-active) {
    background: linear-gradient(135deg, rgba(39, 181, 243, 0.22), rgba(39, 181, 243, 0.08)) !important;
    border-color: rgba(39, 181, 243, 0.42);
    box-shadow: inset 2px 0 0 var(--platform-cyan), 0 4px 12px rgba(0, 0, 0, 0.16);
  }

  :deep(.el-menu--collapse .el-sub-menu.is-active > .el-sub-menu__title) {
    color: var(--el-text-color-regular) !important;
    background: transparent !important;
    border-color: transparent !important;
    box-shadow: none;
  }

  :deep(.el-menu--collapse .el-sub-menu.is-active > .el-sub-menu__title:hover) {
    background: rgba(39, 181, 243, 0.08) !important;
    border-color: rgba(39, 181, 243, 0.14);
  }
}

</style>
