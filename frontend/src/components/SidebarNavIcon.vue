<script setup>
/**
 * 侧边栏主导航图标（宿主内置）。
 *
 * 原先 8 个宿主菜单混用了 Element Plus 的实心图标（Odometer / Grid /
 * TrendCharts / List）与线框图标（Monitor / Box / ShoppingBag / Setting），
 * 视觉重量不一致。这里统一为 24×24 网格、1.8px 圆头描边 + 低透明度双色填充：
 * 颜色全部走 currentColor，菜单激活时随文字一起变为主题青色。
 *
 * 可用名称：overview（运行总览）、hosts（主机资源）、containers（容器资源）、
 * instances（实例服务）、servers（服务器大厅）、games（游戏目录）、tasks（任务中心）、
 * store（插件商店）、settings（系统设置）。未知名称回退为通用图标。
 */
defineProps({
  name: {
    type: String,
    default: "overview",
  },
});
</script>

<template>
  <svg
    class="sidebar-nav-icon"
    :data-icon="name"
    viewBox="0 0 24 24"
    fill="none"
    stroke="currentColor"
    stroke-width="1.8"
    stroke-linecap="round"
    stroke-linejoin="round"
    aria-hidden="true"
    focusable="false"
  >
    <!-- 运行总览：仪表盘 -->
    <g v-if="name === 'overview'">
      <path
        d="M3.6 16.4a8.4 8.4 0 0 1 16.8 0Z"
        fill="currentColor"
        fill-opacity=".14"
        stroke="none"
      />
      <path d="M3.6 16.4a8.4 8.4 0 0 1 16.8 0" />
      <path d="M12 16.4l4.1-5.3" />
      <circle cx="12" cy="16.4" r="1.5" fill="currentColor" stroke="none" />
    </g>

    <!-- 主机资源：双机架服务器 -->
    <g v-else-if="name === 'hosts'">
      <rect
        x="3.8"
        y="4"
        width="16.4"
        height="6.6"
        rx="2.2"
        fill="currentColor"
        fill-opacity=".14"
      />
      <rect x="3.8" y="13.4" width="16.4" height="6.6" rx="2.2" />
      <circle cx="7.3" cy="7.3" r=".95" fill="currentColor" stroke="none" />
      <circle cx="7.3" cy="16.7" r=".95" fill="currentColor" stroke="none" />
      <path d="M15.3 7.3h1.6M15.3 16.7h1.6" />
    </g>

    <!-- 容器资源：等距容器立方体 -->
    <g v-else-if="name === 'containers'">
      <path
        d="M12 3.2 20 7.7 12 12.2 4 7.7Z"
        fill="currentColor"
        fill-opacity=".16"
      />
      <path d="M4 7.7v8.6l8 4.5 8-4.5V7.7" />
      <path d="M4 7.7l8 4.5 8-4.5M12 12.2v8.6" />
    </g>

    <!-- 实例服务：2×2 实例面板 -->
    <g v-else-if="name === 'instances'">
      <rect
        x="3.9"
        y="3.9"
        width="7"
        height="7"
        rx="2"
        fill="currentColor"
        fill-opacity=".16"
      />
      <rect x="13.1" y="3.9" width="7" height="7" rx="2" />
      <rect x="3.9" y="13.1" width="7" height="7" rx="2" />
      <rect
        x="13.1"
        y="13.1"
        width="7"
        height="7"
        rx="2"
        fill="currentColor"
        fill-opacity=".16"
      />
    </g>

    <!-- 游戏目录：游戏手柄 -->
    <g v-else-if="name === 'games'">
      <rect
        x="2.4"
        y="6.6"
        width="19.2"
        height="10.8"
        rx="5.4"
        fill="currentColor"
        fill-opacity=".12"
      />
      <path d="M6.3 10v4M4.3 12h4" />
      <circle cx="15.6" cy="10.6" r="1.05" fill="currentColor" stroke="none" />
      <circle cx="17.6" cy="13.2" r="1.05" fill="currentColor" stroke="none" />
    </g>

    <!-- 服务器大厅：互联节点与直连信号 -->
    <g v-else-if="name === 'servers'">
      <circle cx="5.2" cy="12" r="2.4" fill="currentColor" fill-opacity=".16" />
      <circle cx="18.8" cy="5.8" r="2.4" fill="currentColor" fill-opacity=".16" />
      <circle cx="18.8" cy="18.2" r="2.4" fill="currentColor" fill-opacity=".16" />
      <circle cx="5.2" cy="12" r="2.4" />
      <circle cx="18.8" cy="5.8" r="2.4" />
      <circle cx="18.8" cy="18.2" r="2.4" />
      <path d="M7.4 10.8 16.5 6.9M7.4 13.2l9.1 3.9M18.8 8.2v7.6" />
    </g>

    <!-- 任务中心：任务清单板 -->
    <g v-else-if="name === 'tasks'">
      <rect
        x="4.6"
        y="4.4"
        width="14.8"
        height="16.2"
        rx="2.6"
        fill="currentColor"
        fill-opacity=".12"
      />
      <path
        d="M8.8 2.9h6.4a1.4 1.4 0 0 1 1.4 1.4v1.6H7.4V4.3a1.4 1.4 0 0 1 1.4-1.4Z"
        fill="currentColor"
        stroke="none"
      />
      <path d="M8.3 10.4l1.5 1.5 2.7-3.1" />
      <path d="M14.3 10.6h1.9" />
      <circle cx="9.1" cy="14.8" r=".9" fill="currentColor" stroke="none" />
      <path d="M12 14.8h4.1" />
      <circle cx="9.1" cy="18" r=".9" fill="currentColor" stroke="none" />
      <path d="M12 18h4.1" />
    </g>

    <!-- 插件商店：带雨棚的店面 -->
    <g v-else-if="name === 'store'">
      <path
        d="M4.2 9.6 5.7 4.9A1.9 1.9 0 0 1 7.5 3.6h9a1.9 1.9 0 0 1 1.8 1.3l1.5 4.7Z"
        fill="currentColor"
        fill-opacity=".14"
      />
      <path
        d="M4.2 9.6a2.6 2.6 0 0 0 5.2 0 2.6 2.6 0 0 0 5.2 0 2.6 2.6 0 0 0 5.2 0"
      />
      <path d="M6.1 12v7a2 2 0 0 0 2 2h7.8a2 2 0 0 0 2-2v-7" />
      <path
        d="M10.2 21v-4.1a1.3 1.3 0 0 1 1.3-1.3h1a1.3 1.3 0 0 1 1.3 1.3V21"
      />
    </g>

    <!-- 系统设置：齿轮 -->
    <g v-else-if="name === 'settings'">
      <path
        d="M10.33 5.30 L10.55 2.81 L13.45 2.81 L13.67 5.30 L15.55 6.09 L17.47 4.48 L19.52 6.53 L17.91 8.45 L18.70 10.33 L21.19 10.55 L21.19 13.45 L18.70 13.67 L17.91 15.55 L19.52 17.47 L17.47 19.52 L15.55 17.91 L13.67 18.70 L13.45 21.19 L10.55 21.19 L10.33 18.70 L8.45 17.91 L6.53 19.52 L4.48 17.47 L6.09 15.55 L5.30 13.67 L2.81 13.45 L2.81 10.55 L5.30 10.33 L6.09 8.45 L4.48 6.53 L6.53 4.48 L8.45 6.09 Z"
        fill="currentColor"
        fill-opacity=".14"
      />
      <circle cx="12" cy="12" r="3.1" />
    </g>

    <!-- 未知名称：通用圆环，避免出现空白 -->
    <g v-else>
      <circle cx="12" cy="12" r="8.4" />
      <circle cx="12" cy="12" r="2.2" fill="currentColor" stroke="none" />
    </g>
  </svg>
</template>

<style scoped>
.sidebar-nav-icon {
  display: block;
  flex: 0 0 auto;
  width: 1em;
  height: 1em;
}
</style>
