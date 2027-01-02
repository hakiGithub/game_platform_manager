<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from "vue";
import { ElMessage } from "element-plus";
import { Connection, Refresh, Search } from "@element-plus/icons-vue";
import { getPublicServerLobby } from "@/api/serverLobby";
import LobbyServerCard from "@/components/server-lobby/LobbyServerCard.vue";
import { copyToClipboard } from "@/utils";

const servers = ref([]);
const loading = ref(false);
const refreshing = ref(false);
const errorMessage = ref("");
const updatedAt = ref("");
const keyword = ref("");
const selectedGame = ref("");
const sortBy = ref("popular");
const currentPage = ref(1);
const pageSize = ref(12);
let refreshTimer = null;

const gameTabs = computed(() => {
  const counts = new Map();
  for (const item of servers.value) {
    if (!item.gameCode) continue;
    const prev = counts.get(item.gameCode);
    counts.set(item.gameCode, {
      code: item.gameCode,
      name: item.gameName || item.gameCode,
      count: (prev?.count || 0) + 1,
    });
  }
  return [...counts.values()].sort(
    (a, b) => b.count - a.count || a.name.localeCompare(b.name, "zh-CN"),
  );
});

const totalPlayers = computed(() =>
  servers.value.reduce(
    (sum, item) => sum + (Number(item.onlinePlayers) || 0),
    0,
  ),
);

const filteredServers = computed(() => {
  const term = keyword.value.trim().toLowerCase();
  const list = servers.value.filter((item) => {
    if (selectedGame.value && item.gameCode !== selectedGame.value)
      return false;
    if (!term) return true;
    return [
      item.instanceName,
      item.gameName,
      item.gameCode,
      item.hostName,
      item.endpoint,
    ].some((value) => value && String(value).toLowerCase().includes(term));
  });
  return [...list].sort((a, b) => {
    if (sortBy.value === "name") {
      return String(a.instanceName || "").localeCompare(
        String(b.instanceName || ""),
        "zh-CN",
      );
    }
    if (sortBy.value === "name-desc") {
      return String(b.instanceName || "").localeCompare(
        String(a.instanceName || ""),
        "zh-CN",
      );
    }
    return (Number(b.onlinePlayers) || 0) - (Number(a.onlinePlayers) || 0);
  });
});

const visibleServers = computed(() => {
  const start = (currentPage.value - 1) * pageSize.value;
  return filteredServers.value.slice(start, start + pageSize.value);
});

function selectGame(code) {
  selectedGame.value = code;
  currentPage.value = 1;
}

async function loadServers(silent = false) {
  if (silent) refreshing.value = true;
  else loading.value = true;
  errorMessage.value = "";
  try {
    const data = await getPublicServerLobby();
    servers.value = Array.isArray(data) ? data : [];
    updatedAt.value = new Date().toLocaleTimeString("zh-CN", { hour12: false });
    const maxPage = Math.max(
      1,
      Math.ceil(filteredServers.value.length / pageSize.value),
    );
    if (currentPage.value > maxPage) currentPage.value = maxPage;
  } catch (error) {
    errorMessage.value = error?.message || "暂时无法获取服务器列表";
    if (!silent) ElMessage.error(errorMessage.value);
  } finally {
    loading.value = false;
    refreshing.value = false;
  }
}

async function handleCopy(text, message) {
  if (!text) return;
  try {
    await copyToClipboard(text);
    ElMessage.success(message);
  } catch {
    ElMessage.error("复制失败，请手动复制地址");
  }
}

function handleLaunch(server) {
  ElMessage.success(`正在唤起客户端连接「${server.instanceName}」…`);
}

onMounted(() => {
  document.documentElement.classList.add("server-lobby-active");
  loadServers();
  refreshTimer = window.setInterval(() => loadServers(true), 30_000);
});

onBeforeUnmount(() => {
  document.documentElement.classList.remove("server-lobby-active");
  if (refreshTimer) window.clearInterval(refreshTimer);
});
</script>

<template>
  <div class="server-lobby-site">
    <header class="site-header">
      <div class="container header-inner">
        <a class="site-brand" href="/server-lobby" aria-label="服务器大厅首页">
          <span class="brand-emblem"
            ><el-icon :size="22"><Connection /></el-icon
          ></span>
          <span class="brand-text">
            <strong>SERVER LOBBY</strong>
            <small>联机服务器大厅</small>
          </span>
        </a>

        <div class="header-right">
          <span class="sync-state">
            <i aria-hidden="true"></i
            >{{ updatedAt ? `${updatedAt} 已同步` : "正在连接目录" }}
          </span>
          <button
            type="button"
            class="ghost-button"
            data-testid="lobby-refresh"
            :disabled="refreshing"
            @click="loadServers(true)"
          >
            <el-icon :class="{ 'is-spinning': refreshing }"
              ><Refresh
            /></el-icon>
            刷新
          </button>
          <a class="admin-link" href="/workspace/overview">管理后台</a>
        </div>
      </div>
    </header>

    <main>
      <section class="hero-section">
        <div class="container hero-content">
          <div class="hero-copy">
            <span class="eyebrow">MULTIPLAYER SERVER DIRECTORY</span>
            <h1>游戏服务器大厅</h1>
            <p class="hero-subtitle">
              发现正在运行的联机世界。复制地址直达游戏，或使用 Steam
              一键加入服务器。
            </p>

            <div class="hero-stats" aria-label="服务器统计">
              <div>
                <strong data-testid="online-server-count">{{
                  servers.length
                }}</strong
                ><span>在线服务器</span>
              </div>
              <div>
                <strong data-testid="total-player-count">{{
                  totalPlayers
                }}</strong
                ><span>当前玩家</span>
              </div>
              <div>
                <strong>{{ gameTabs.length }}</strong
                ><span>开放游戏</span>
              </div>
            </div>
          </div>
          <div class="hero-orbit" aria-hidden="true">
            <div class="orbit-ring ring-one"></div>
            <div class="orbit-ring ring-two"></div>
            <div class="orbit-core">
              <el-icon :size="42"><Connection /></el-icon>
            </div>
          </div>
        </div>
      </section>

      <section class="container directory-section">
        <div class="search-row">
          <label class="search-box">
            <el-icon :size="20"><Search /></el-icon>
            <input
              v-model="keyword"
              type="search"
              placeholder="搜索服务器名称、游戏或地址…"
              aria-label="搜索服务器"
              data-testid="lobby-search"
              @input="currentPage = 1"
            />
            <button
              v-if="keyword"
              type="button"
              class="clear-search"
              aria-label="清空搜索"
              @click="
                keyword = '';
                currentPage = 1;
              "
            >
              ×
            </button>
          </label>

          <div class="sort-tabs" role="group" aria-label="排序方式">
            <button
              type="button"
              :class="{ active: sortBy === 'popular' }"
              @click="
                sortBy = 'popular';
                currentPage = 1;
              "
            >
              人数优先
            </button>
            <button
              type="button"
              :class="{ active: sortBy === 'name' }"
              @click="
                sortBy = 'name';
                currentPage = 1;
              "
            >
              名称 A–Z
            </button>
          </div>
        </div>

        <div v-if="gameTabs.length" class="game-pills" aria-label="游戏筛选">
          <button
            type="button"
            class="game-pill"
            :class="{ active: selectedGame === '' }"
            @click="selectGame('')"
          >
            全部游戏 <span>{{ servers.length }}</span>
          </button>
          <button
            v-for="game in gameTabs"
            :key="game.code"
            type="button"
            class="game-pill"
            :class="{ active: selectedGame === game.code }"
            @click="selectGame(game.code)"
          >
            {{ game.name }} <span>{{ game.count }}</span>
          </button>
        </div>

        <div class="section-heading">
          <h2>在线服务器</h2>
          <span
            >显示 {{ filteredServers.length }} / {{ servers.length }} 个服务器 ·
            全部实例均处于可连接状态</span
          >
        </div>

        <div v-loading="loading" class="lobby-content">
          <div
            v-if="visibleServers.length"
            class="lobby-grid"
            data-testid="lobby-grid"
          >
            <LobbyServerCard
              v-for="item in visibleServers"
              :key="item.instanceId"
              :server="item"
              @copy="handleCopy"
              @launch="handleLaunch"
            />
          </div>

          <div v-else-if="!loading && !errorMessage" class="empty-panel">
            <el-icon :size="42"><Connection /></el-icon>
            <h3>
              {{ servers.length ? "没有匹配的服务器" : "当前暂无在线服务器" }}
            </h3>
            <p>
              {{
                servers.length
                  ? "换个关键词或切换游戏分类试试。"
                  : "服务器启动上线后会自动出现在这里，欢迎稍后再来看看。"
              }}
            </p>
            <button
              v-if="servers.length"
              type="button"
              class="pill-cta"
              @click="
                keyword = '';
                selectGame('');
              "
            >
              清除筛选
            </button>
            <button
              v-else
              type="button"
              class="pill-cta"
              @click="loadServers()"
            >
              重新查询
            </button>
          </div>

          <div
            v-if="errorMessage && !loading"
            class="error-banner"
            role="alert"
          >
            {{ errorMessage }}
            <button type="button" class="text-retry" @click="loadServers()">
              重试
            </button>
          </div>
        </div>

        <div v-if="filteredServers.length > pageSize" class="pager-wrap">
          <el-pagination
            v-model:current-page="currentPage"
            v-model:page-size="pageSize"
            background
            layout="prev, pager, next"
            :page-sizes="[12, 24, 48]"
            :total="filteredServers.length"
          />
        </div>
      </section>
    </main>

    <footer class="site-footer">
      <div class="container">
        <span>SERVER LOBBY · 公开只读服务器列表</span>
        <span>仅展示运行中可连接实例，不公开管理信息与主机 SSH 地址</span>
      </div>
    </footer>
  </div>
</template>

<style lang="scss">
/* 独立站点页面不受管理后台 992px 最小宽度与固定 body 滚动约束。 */
html.server-lobby-active,
html.server-lobby-active body,
html.server-lobby-active #app {
  min-width: 0 !important;
  height: auto;
  min-height: 100%;
}

html.server-lobby-active body {
  overflow-y: auto !important;
  background: var(--platform-bg-page);
}
</style>

<style lang="scss" scoped>
.server-lobby-site {
  min-height: 100vh;
  color: var(--platform-text-regular);
  background:
    radial-gradient(
      circle at 78% 12%,
      color-mix(in srgb, var(--platform-cyan) 13%, transparent),
      transparent 32%
    ),
    radial-gradient(
      circle at 15% 30%,
      color-mix(in srgb, var(--platform-status-running) 6%, transparent),
      transparent 28%
    ),
    var(--platform-bg-page);
  overflow-x: hidden;
}

.container {
  width: min(1240px, calc(100% - 48px));
  margin: 0 auto;
}

.site-header {
  position: sticky;
  top: 0;
  z-index: 20;
  background: color-mix(in srgb, var(--platform-bg-page) 88%, transparent);
  border-bottom: 1px solid var(--platform-line);
  backdrop-filter: blur(14px);
}

.header-inner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  min-height: 72px;
  gap: var(--platform-spacing-md);
}

.site-brand {
  display: inline-flex;
  align-items: center;
  gap: 12px;
  color: inherit;
  text-decoration: none;
}

.brand-emblem {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 40px;
  height: 40px;
  color: var(--platform-surface-0);
  background: var(--platform-cyan);
  border-radius: var(--platform-card-radius);
  box-shadow: 0 8px 22px
    color-mix(in srgb, var(--platform-cyan) 28%, transparent);
}

.brand-text {
  display: flex;
  flex-direction: column;
  gap: 2px;

  strong {
    color: var(--platform-text-primary);
    font-family: var(--platform-font-family-mono);
    font-size: var(--platform-font-size-base);
    letter-spacing: 0.12em;
  }

  small {
    color: var(--platform-text-muted);
    font-size: var(--platform-font-size-xs);
  }
}

.header-right {
  display: flex;
  align-items: center;
  gap: var(--platform-spacing-md);
}

.sync-state {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  color: var(--platform-text-muted);
  font-size: var(--platform-font-size-xs);

  i {
    width: 7px;
    height: 7px;
    background: var(--platform-status-running);
    border-radius: 50%;
    box-shadow: 0 0 10px var(--platform-status-running);
  }
}

.ghost-button,
.admin-link {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 7px 12px;
  color: var(--platform-text-regular);
  font-size: var(--platform-font-size-sm);
  cursor: pointer;
  background: var(--platform-surface-1);
  border: 1px solid var(--platform-line);
  border-radius: var(--el-border-radius-base);
  text-decoration: none;

  &:hover {
    color: var(--platform-cyan);
    border-color: var(--platform-cyan);
  }
}

.admin-link {
  color: var(--platform-text-muted);
  background: transparent;
}

.hero-section {
  position: relative;
  border-bottom: 1px solid
    color-mix(in srgb, var(--platform-line) 70%, transparent);
}

.hero-content {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding-top: var(--platform-spacing-xl);
  padding-bottom: var(--platform-spacing-xl);
  gap: var(--platform-spacing-xl);
}

.hero-copy {
  max-width: 740px;

  h1 {
    margin: 12px 0 14px;
    color: var(--platform-text-primary);
    font-size: clamp(32px, 4vw, 48px);
    line-height: 1.15;
    letter-spacing: -0.02em;
  }
}

.eyebrow {
  color: var(--platform-cyan);
  font-family: var(--platform-font-family-mono);
  font-size: var(--platform-font-size-xs);
  letter-spacing: 0.2em;
}

.hero-subtitle {
  margin: 0;
  color: var(--platform-text-secondary);
  font-size: var(--platform-font-size-md);
  line-height: 1.7;
}

.hero-stats {
  display: flex;
  gap: 0;
  margin-top: var(--platform-spacing-lg);

  div {
    display: flex;
    flex-direction: column;
    gap: 3px;
    padding-right: var(--platform-spacing-lg);
    margin-right: var(--platform-spacing-lg);
    border-right: 1px solid var(--platform-line);

    &:last-child {
      margin-right: 0;
      border-right: 0;
    }
  }

  strong {
    color: var(--platform-text-primary);
    font-family: var(--platform-font-family-mono);
    font-size: 30px;
  }

  span {
    color: var(--platform-text-muted);
    font-size: var(--platform-font-size-xs);
  }
}

.hero-orbit {
  position: relative;
  display: flex;
  flex: 0 0 190px;
  align-items: center;
  justify-content: center;
  width: 190px;
  height: 190px;
}

.orbit-ring {
  position: absolute;
  border: 1px solid color-mix(in srgb, var(--platform-cyan) 24%, transparent);
  border-radius: 50%;

  &.ring-one {
    inset: 8px;
    border-style: dashed;
  }

  &.ring-two {
    inset: 30px;
    background: color-mix(in srgb, var(--platform-cyan) 5%, transparent);
  }
}

.orbit-core {
  z-index: 1;
  display: flex;
  align-items: center;
  justify-content: center;
  width: 86px;
  height: 86px;
  color: var(--platform-cyan);
  background: var(--platform-surface-1);
  border: 1px solid
    color-mix(in srgb, var(--platform-cyan) 45%, var(--platform-line));
  border-radius: 50%;
  box-shadow: 0 0 38px color-mix(in srgb, var(--platform-cyan) 22%, transparent);
}

.directory-section {
  padding-top: var(--platform-spacing-lg);
  padding-bottom: var(--platform-spacing-xl);
}

.search-row {
  display: flex;
  align-items: center;
  gap: var(--platform-spacing-md);
}

.search-box {
  display: flex;
  flex: 1;
  align-items: center;
  gap: 10px;
  min-height: 50px;
  padding: 0 16px;
  color: var(--platform-text-muted);
  background: var(--platform-surface-1);
  border: 1px solid var(--platform-line);
  border-radius: var(--el-border-radius-base);
  transition: border-color var(--el-transition-duration-fast);

  &:focus-within {
    border-color: var(--platform-cyan);
  }

  input {
    min-width: 0;
    flex: 1;
    color: var(--platform-text-primary);
    font: inherit;
    font-size: var(--platform-font-size-base);
    background: transparent;
    border: 0;
    outline: 0;

    &::placeholder {
      color: var(--platform-text-muted);
    }

    &::-webkit-search-cancel-button {
      display: none;
    }
  }
}

.clear-search {
  color: var(--platform-text-muted);
  font-size: 20px;
  cursor: pointer;
  background: none;
  border: 0;
}

.sort-tabs {
  display: flex;
  padding: 4px;
  background: var(--platform-surface-1);
  border: 1px solid var(--platform-line);
  border-radius: var(--el-border-radius-base);

  button {
    padding: 8px 14px;
    color: var(--platform-text-muted);
    font-size: var(--platform-font-size-sm);
    cursor: pointer;
    background: transparent;
    border: 0;
    border-radius: var(--el-border-radius-small);

    &.active {
      color: var(--platform-cyan);
      background: var(--platform-bg-hover);
    }
  }
}

.game-pills {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: var(--platform-spacing-md);
}

.game-pill {
  padding: 7px 13px;
  color: var(--platform-text-secondary);
  font-size: var(--platform-font-size-sm);
  cursor: pointer;
  background: var(--platform-surface-1);
  border: 1px solid var(--platform-line);
  border-radius: 999px;

  span {
    margin-left: 5px;
    color: var(--platform-text-muted);
    font-family: var(--platform-font-family-mono);
    font-size: var(--platform-font-size-xs);
  }

  &.active {
    color: var(--platform-cyan);
    background: color-mix(
      in srgb,
      var(--platform-cyan) 12%,
      var(--platform-surface-1)
    );
    border-color: color-mix(
      in srgb,
      var(--platform-cyan) 52%,
      var(--platform-line)
    );

    span {
      color: var(--platform-cyan);
    }
  }
}

.section-heading {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: var(--platform-spacing-md);
  margin: var(--platform-spacing-lg) 0 var(--platform-spacing-md);

  h2 {
    margin: 0;
    color: var(--platform-text-primary);
    font-size: var(--platform-font-size-lg);
  }

  span {
    color: var(--platform-text-muted);
    font-size: var(--platform-font-size-xs);
  }
}

.lobby-content {
  min-height: 280px;
}

.lobby-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: var(--platform-spacing-md);
}

.empty-panel {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  min-height: 300px;
  padding: var(--platform-spacing-xl);
  text-align: center;
  background: var(--platform-surface-1);
  border: 1px dashed var(--platform-line);
  border-radius: var(--platform-card-radius);

  .el-icon {
    color: var(--platform-cyan);
  }

  h3 {
    margin: 14px 0 8px;
    color: var(--platform-text-primary);
    font-size: var(--platform-font-size-lg);
  }

  p {
    max-width: 520px;
    margin: 0 0 var(--platform-spacing-md);
    color: var(--platform-text-muted);
    line-height: 1.7;
  }
}

.pill-cta,
.text-retry {
  color: var(--platform-cyan);
  cursor: pointer;
  background: var(--platform-bg-hover);
  border: 1px solid
    color-mix(in srgb, var(--platform-cyan) 40%, var(--platform-line));
  border-radius: 999px;
}

.pill-cta {
  padding: 8px 18px;
}

.error-banner {
  margin-top: var(--platform-spacing-md);
  padding: 12px 16px;
  color: var(--platform-amber);
  background: color-mix(
    in srgb,
    var(--platform-amber) 10%,
    var(--platform-surface-1)
  );
  border: 1px solid
    color-mix(in srgb, var(--platform-amber) 35%, var(--platform-line));
  border-radius: var(--el-border-radius-base);
}

.text-retry {
  margin-left: 12px;
  padding: 4px 12px;
}

.pager-wrap {
  display: flex;
  justify-content: center;
  margin-top: var(--platform-spacing-lg);
}

.site-footer {
  padding: var(--platform-spacing-lg) 0;
  color: var(--platform-text-muted);
  font-size: var(--platform-font-size-xs);
  border-top: 1px solid var(--platform-line);

  .container {
    display: flex;
    justify-content: space-between;
    gap: var(--platform-spacing-md);
  }
}

.is-spinning {
  animation: spin 1s linear infinite;
}

@keyframes spin {
  to {
    transform: rotate(360deg);
  }
}

@media (max-width: 1060px) {
  .lobby-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 720px) {
  .container {
    width: min(100% - 32px, 1240px);
  }

  .sync-state,
  .hero-orbit {
    display: none;
  }

  .header-right {
    gap: 8px;
  }

  .hero-content {
    padding-top: var(--platform-spacing-lg);
  }

  .hero-stats div {
    padding-right: var(--platform-spacing-md);
    margin-right: var(--platform-spacing-md);
  }

  .search-row {
    align-items: stretch;
    flex-direction: column;
  }

  .sort-tabs {
    align-self: flex-start;
  }

  .lobby-grid {
    grid-template-columns: minmax(0, 1fr);
  }

  .section-heading {
    align-items: flex-start;
    flex-direction: column;
    gap: 4px;
  }

  .site-footer .container {
    flex-direction: column;
  }
}
</style>
