<script setup>
import {
  computed,
  onBeforeUnmount,
  onMounted,
  reactive,
  ref,
  watch,
} from "vue";
import { useRouter } from "vue-router";
import { ElMessage } from "element-plus";
import { Connection, Refresh, Search } from "@element-plus/icons-vue";
import {
  getServerBrowserList,
  updateServerConnection,
} from "@/api/serverBrowser";
import ServerBrowserCard from "@/components/server-browser/ServerBrowserCard.vue";
import { copyToClipboard } from "@/utils";

const router = useRouter();
const allServers = ref([]);
const loading = ref(false);
const refreshing = ref(false);
const loadError = ref("");
const lastRefreshAt = ref("");

const filters = reactive({
  keyword: "",
  gameCode: "",
  connectableOnly: true,
  sortBy: "recommended",
});
const pagination = reactive({ current: 1, size: 12 });
const dialogVisible = ref(false);
const savingOverride = ref(false);
const editingServer = ref(null);
const overrideForm = reactive({ address: "", port: null });
let refreshTimer = null;

const gameOptions = computed(() => {
  const map = new Map();
  for (const item of allServers.value) {
    if (item.gameCode && !map.has(item.gameCode)) {
      map.set(item.gameCode, item.gameName || item.gameCode);
    }
  }
  return [...map.entries()]
    .map(([value, label]) => ({ value, label }))
    .sort((a, b) => a.label.localeCompare(b.label, "zh-CN"));
});

const connectableServers = computed(() =>
  allServers.value.filter((item) => item.connectable),
);
const onlinePlayerTotal = computed(() =>
  connectableServers.value.reduce(
    (sum, item) => sum + (Number(item.onlinePlayers) || 0),
    0,
  ),
);
const steamServerCount = computed(
  () =>
    allServers.value.filter((item) => item.connectionType === "steam").length,
);

const filteredServers = computed(() => {
  const keyword = filters.keyword.trim().toLowerCase();
  const result = allServers.value.filter((item) => {
    if (filters.connectableOnly && !item.connectable) return false;
    if (filters.gameCode && item.gameCode !== filters.gameCode) return false;
    if (!keyword) return true;
    return [
      item.instanceName,
      item.gameName,
      item.gameCode,
      item.hostName,
      item.endpoint,
      item.remark,
    ].some((field) => field && String(field).toLowerCase().includes(keyword));
  });
  return [...result].sort((a, b) => {
    if (filters.sortBy === "players") {
      return (Number(b.onlinePlayers) || 0) - (Number(a.onlinePlayers) || 0);
    }
    if (filters.sortBy === "name") {
      return String(a.instanceName || "").localeCompare(
        String(b.instanceName || ""),
        "zh-CN",
      );
    }
    if (Boolean(b.connectable) !== Boolean(a.connectable))
      return b.connectable ? 1 : -1;
    return (Number(b.onlinePlayers) || 0) - (Number(a.onlinePlayers) || 0);
  });
});

const pagedServers = computed(() => {
  const start = (pagination.current - 1) * pagination.size;
  return filteredServers.value.slice(start, start + pagination.size);
});

watch(
  filters,
  () => {
    pagination.current = 1;
  },
  { deep: true },
);
watch(
  () => pagination.size,
  () => {
    pagination.current = 1;
  },
);

async function fetchServers({ silent = false } = {}) {
  if (silent) refreshing.value = true;
  else loading.value = true;
  loadError.value = "";
  try {
    const data = await getServerBrowserList();
    allServers.value = Array.isArray(data) ? data : [];
    lastRefreshAt.value = new Date().toLocaleTimeString("zh-CN", {
      hour12: false,
    });
    const maxPage = Math.max(
      1,
      Math.ceil(filteredServers.value.length / pagination.size),
    );
    if (pagination.current > maxPage) pagination.current = maxPage;
  } catch (error) {
    loadError.value = error?.message || "服务器目录加载失败";
    if (!silent) ElMessage.error(loadError.value);
  } finally {
    loading.value = false;
    refreshing.value = false;
  }
}

function resetFilters() {
  filters.keyword = "";
  filters.gameCode = "";
  filters.connectableOnly = true;
  filters.sortBy = "recommended";
}

async function handleCopy(text, successText) {
  if (!text) return;
  try {
    await copyToClipboard(text);
    ElMessage.success(successText);
  } catch {
    ElMessage.error("复制失败，请手动复制");
  }
}

function handleManage(server) {
  router.push(`/services/instances/detail/${server.instanceId}`);
}

function openConnectionDialog(server) {
  editingServer.value = server;
  overrideForm.address =
    server.configuredConnectAddress || server.address || "";
  overrideForm.port =
    server.configuredConnectAddress && server.port ? server.port : null;
  dialogVisible.value = true;
}

async function saveConnectionOverride(clear = false) {
  if (!editingServer.value) return;
  savingOverride.value = true;
  try {
    const address = clear ? "" : overrideForm.address.trim();
    const port = clear || !address ? null : overrideForm.port;
    const updated = await updateServerConnection(
      editingServer.value.instanceId,
      { address, port },
    );
    const index = allServers.value.findIndex(
      (item) => item.instanceId === updated.instanceId,
    );
    if (index >= 0) allServers.value.splice(index, 1, updated);
    else allServers.value.push(updated);
    dialogVisible.value = false;
    ElMessage.success(clear ? "已恢复主机默认连接地址" : "玩家连接地址已更新");
  } catch (error) {
    ElMessage.error(error?.message || "保存连接地址失败");
  } finally {
    savingOverride.value = false;
  }
}

function handleLaunch(server) {
  ElMessage.success(
    `正在通过${server.connectionType === "steam" ? " Steam " : "客户端协议"}连接「${server.instanceName}」…`,
  );
}

onMounted(() => {
  fetchServers();
  refreshTimer = window.setInterval(
    () => fetchServers({ silent: true }),
    30000,
  );
});

onBeforeUnmount(() => {
  if (refreshTimer) window.clearInterval(refreshTimer);
});
</script>

<template>
  <div class="server-browser-page">
    <section class="lobby-hero">
      <div class="hero-copy">
        <span class="section-kicker">SERVER DIRECTORY / LIVE LOBBY</span>
        <h1>服务器大厅</h1>
        <p>
          像游戏官网服务器列表一样浏览平台已部署的联机世界。复制地址直达多人游戏，或用
          Steam 一键连接。
        </p>
      </div>
      <div class="hero-actions">
        <div class="lobby-live-status">
          <span class="live-beacon" aria-hidden="true"></span>
          <div>
            <strong>{{ connectableServers.length }} 台服务器可连接</strong>
            <small>{{
              lastRefreshAt ? `最近同步 ${lastRefreshAt}` : "正在同步目录…"
            }}</small>
          </div>
        </div>
        <el-button
          :icon="Refresh"
          :loading="refreshing"
          @click="fetchServers({ silent: true })"
        >
          刷新状态
        </el-button>
      </div>
    </section>

    <section class="stats-strip" aria-label="服务器大厅统计">
      <div class="stat-card is-accent">
        <span>可连接</span>
        <strong>{{ connectableServers.length }}</strong>
        <small>运行中且地址端口有效</small>
      </div>
      <div class="stat-card">
        <span>已部署实例</span>
        <strong>{{ allServers.length }}</strong>
        <small>不含未安装记录</small>
      </div>
      <div class="stat-card">
        <span>在线玩家</span>
        <strong>{{ onlinePlayerTotal }}</strong>
        <small>平台当前统计人数</small>
      </div>
      <div class="stat-card">
        <span>Steam 服务器</span>
        <strong>{{ steamServerCount }}</strong>
        <small>支持 Steam 直连配置</small>
      </div>
    </section>

    <section class="filter-bar" aria-label="筛选服务器">
      <el-input
        v-model="filters.keyword"
        class="keyword-input"
        clearable
        :prefix-icon="Search"
        placeholder="搜索服务器、游戏、主机或连接地址…"
        aria-label="搜索服务器"
        data-testid="server-search"
      />
      <el-select
        v-model="filters.gameCode"
        class="game-select"
        clearable
        filterable
        placeholder="全部游戏"
        aria-label="按游戏筛选"
        data-testid="game-filter"
      >
        <el-option
          v-for="option in gameOptions"
          :key="option.value"
          :label="option.label"
          :value="option.value"
        />
      </el-select>
      <el-select
        v-model="filters.sortBy"
        class="sort-select"
        aria-label="排序方式"
      >
        <el-option label="推荐排序" value="recommended" />
        <el-option label="人数优先" value="players" />
        <el-option label="名称排序" value="name" />
      </el-select>
      <el-checkbox
        v-model="filters.connectableOnly"
        label="仅看可连接"
        data-testid="connectable-only"
      />
      <el-button link type="primary" @click="resetFilters">重置筛选</el-button>
      <span class="result-count">{{ filteredServers.length }} 个服务器</span>
    </section>

    <section v-loading="loading" class="directory-body" aria-live="polite">
      <el-alert
        v-if="loadError && !loading"
        type="error"
        :closable="false"
        show-icon
        class="load-error"
      >
        <template #title>
          {{ loadError }}
          <el-button link type="primary" @click="fetchServers()"
            >重新加载</el-button
          >
        </template>
      </el-alert>

      <div
        v-if="pagedServers.length"
        class="server-grid"
        data-testid="server-grid"
      >
        <ServerBrowserCard
          v-for="server in pagedServers"
          :key="server.instanceId"
          :server="server"
          @copy="handleCopy"
          @edit="openConnectionDialog"
          @manage="handleManage"
          @launch="handleLaunch"
        />
      </div>

      <div v-else-if="!loading && !loadError" class="empty-state">
        <el-icon :size="42"><Connection /></el-icon>
        <h2>
          {{
            allServers.length ? "没有符合条件的服务器" : "还没有已部署的服务器"
          }}
        </h2>
        <p v-if="allServers.length && filters.connectableOnly">
          当前没有运行中的可连接实例，可以关闭「仅看可连接」查看已停止实例，或启动服务器后再来。
        </p>
        <p v-else-if="allServers.length">请调整关键词或游戏筛选条件。</p>
        <p v-else>前往实例部署页创建第一台游戏服务器，它会自动出现在这里。</p>
        <el-button v-if="allServers.length" @click="resetFilters"
          >清除筛选</el-button
        >
        <el-button
          v-else
          type="primary"
          @click="router.push('/services/instances/deploy')"
          >部署游戏服务器</el-button
        >
      </div>
    </section>

    <div v-if="filteredServers.length > pagination.size" class="pagination-row">
      <el-pagination
        v-model:current-page="pagination.current"
        v-model:page-size="pagination.size"
        background
        layout="total, sizes, prev, pager, next"
        :page-sizes="[12, 24, 48]"
        :total="filteredServers.length"
      />
    </div>

    <el-dialog
      v-model="dialogVisible"
      title="玩家连接设置"
      width="480px"
      class="connection-dialog"
      destroy-on-close
    >
      <p class="dialog-intro">
        设置玩家实际使用的域名、公网 IP
        或端口转发后的端口。这里只影响大厅连接入口，不会修改主机 SSH
        地址或服务器监听端口。
      </p>
      <el-form label-position="top" @submit.prevent>
        <el-form-item label="玩家连接地址（IP 或域名）">
          <el-input
            v-model="overrideForm.address"
            clearable
            placeholder="例如 play.example.com 或 203.0.113.10"
            data-testid="connection-address-input"
          />
        </el-form-item>
        <el-form-item label="玩家连接端口（可选）">
          <el-input-number
            v-model="overrideForm.port"
            :min="1"
            :max="65535"
            controls-position="right"
            placeholder="留空使用实例游戏端口"
            style="width: 100%"
            data-testid="connection-port-input"
          />
        </el-form-item>
      </el-form>
      <p v-if="editingServer" class="ssh-reference">
        主机 SSH 地址参考：{{ editingServer.hostIp || "未知" }} ·
        清空地址并保存即可恢复默认。
      </p>
      <template #footer>
        <el-button
          :disabled="savingOverride"
          @click="saveConnectionOverride(true)"
          >恢复默认</el-button
        >
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="savingOverride"
          @click="saveConnectionOverride(false)"
        >
          保存设置
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style lang="scss" scoped>
.server-browser-page {
  display: flex;
  flex-direction: column;
  gap: var(--platform-spacing-md);
  min-height: 100%;
  color: var(--platform-text-regular);
}

.lobby-hero {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--platform-spacing-lg);
  padding: var(--platform-spacing-lg) var(--platform-card-padding);
  background:
    radial-gradient(
      circle at 85% 15%,
      color-mix(in srgb, var(--platform-cyan) 14%, transparent),
      transparent 36%
    ),
    var(--platform-surface-1);
  border: 1px solid var(--platform-line);
  border-radius: var(--platform-card-radius);
}

.hero-copy {
  max-width: 760px;

  h1 {
    margin: 6px 0 10px;
    color: var(--platform-text-primary);
    font-size: var(--platform-font-size-xl);
    line-height: 1.25;
  }

  p {
    margin: 0;
    color: var(--platform-text-secondary);
    font-size: var(--platform-font-size-base);
    line-height: 1.65;
  }
}

.section-kicker {
  color: var(--platform-cyan);
  font-family: var(--platform-font-family-mono);
  font-size: var(--platform-font-size-xs);
  letter-spacing: 0.12em;
}

.hero-actions {
  display: flex;
  flex: 0 0 auto;
  align-items: center;
  gap: var(--platform-spacing-md);
}

.lobby-live-status {
  display: flex;
  align-items: center;
  gap: 10px;

  div {
    display: flex;
    flex-direction: column;
    gap: 3px;
  }

  strong {
    color: var(--platform-text-primary);
    font-size: var(--platform-font-size-sm);
  }

  small {
    color: var(--platform-text-muted);
    font-size: var(--platform-font-size-xs);
  }
}

.live-beacon {
  width: 10px;
  height: 10px;
  background: var(--platform-status-running);
  border-radius: 50%;
  box-shadow: 0 0 0 5px
    color-mix(in srgb, var(--platform-status-running) 15%, transparent);
}

.stats-strip {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: var(--platform-spacing-md);
}

.stat-card {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: var(--platform-spacing-md) var(--platform-card-padding);
  background: var(--platform-surface-1);
  border: 1px solid var(--platform-line);
  border-radius: var(--platform-card-radius);

  span {
    color: var(--platform-text-secondary);
    font-size: var(--platform-font-size-sm);
  }

  strong {
    color: var(--platform-text-primary);
    font-family: var(--platform-font-family-mono);
    font-size: var(--platform-font-size-xl);
    line-height: 1.2;
  }

  small {
    color: var(--platform-text-muted);
    font-size: var(--platform-font-size-xs);
  }

  &.is-accent {
    border-color: color-mix(
      in srgb,
      var(--platform-cyan) 42%,
      var(--platform-line)
    );

    strong {
      color: var(--platform-cyan);
    }
  }
}

.filter-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--platform-spacing-sm);
  padding: var(--platform-spacing-md);
  background: var(--platform-surface-1);
  border: 1px solid var(--platform-line);
  border-radius: var(--platform-card-radius);
}

.keyword-input {
  flex: 1 1 280px;
  min-width: 220px;
}

.game-select {
  flex: 0 1 210px;
  min-width: 160px;
}

.sort-select {
  width: 140px;
}

.result-count {
  margin-left: auto;
  color: var(--platform-text-muted);
  font-size: var(--platform-font-size-xs);
}

.directory-body {
  min-height: 240px;
}

.server-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(370px, 1fr));
  gap: var(--platform-spacing-md);
}

.empty-state {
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

  h2 {
    margin: var(--platform-spacing-md) 0 var(--platform-spacing-xs);
    color: var(--platform-text-primary);
    font-size: var(--platform-font-size-lg);
  }

  p {
    max-width: 560px;
    margin: 0 0 var(--platform-spacing-md);
    color: var(--platform-text-secondary);
    line-height: 1.7;
  }
}

.pagination-row {
  display: flex;
  justify-content: flex-end;
  padding: var(--platform-spacing-sm) 0;
}

.dialog-intro,
.ssh-reference {
  margin: 0 0 var(--platform-spacing-md);
  color: var(--platform-text-secondary);
  font-size: var(--platform-font-size-sm);
  line-height: 1.65;
}

.ssh-reference {
  margin-bottom: 0;
  color: var(--platform-text-muted);
  font-family: var(--platform-font-family-mono);
  font-size: var(--platform-font-size-xs);
}

@media (max-width: 1100px) {
  .stats-strip {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .lobby-hero {
    align-items: flex-start;
    flex-direction: column;
  }
}

@media (max-width: 640px) {
  .server-grid {
    grid-template-columns: minmax(0, 1fr);
  }

  .stats-strip {
    grid-template-columns: 1fr 1fr;
    gap: var(--platform-spacing-sm);
  }

  .hero-actions {
    width: 100%;
    align-items: flex-start;
    flex-direction: column;
  }

  .result-count {
    margin-left: 0;
  }
}
</style>
