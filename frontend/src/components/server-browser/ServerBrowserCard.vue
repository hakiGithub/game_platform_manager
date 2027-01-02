<script setup>
import { computed, ref, watch } from "vue";
import {
  Connection,
  CopyDocument,
  Picture,
  Setting,
  User,
  VideoPlay,
} from "@element-plus/icons-vue";
import { labelOf } from "@/utils/deployType";
import { statusType } from "@/utils/instanceStatus";
import {
  connectionTypeLabel,
  fallbackDescription,
  formatPlayerCount,
  iconCandidates,
  isSafeLaunchUrl,
} from "@/utils/serverConnect";

const props = defineProps({
  server: { type: Object, required: true },
});
const emit = defineEmits(["copy", "edit", "manage", "launch"]);

const failedIcons = ref(0);
const candidates = computed(() => iconCandidates(props.server));
const currentIcon = computed(() =>
  failedIcons.value < candidates.value.length
    ? candidates.value[failedIcons.value]
    : "",
);
watch(
  () => [props.server.gameCode, props.server.iconUrl],
  () => {
    failedIcons.value = 0;
  },
);

const canLaunch = computed(() =>
  Boolean(props.server.connectable && isSafeLaunchUrl(props.server.launchUrl)),
);
const isSteam = computed(() => props.server.connectionType === "steam");
const primaryLabel = computed(
  () =>
    props.server.launchLabel || (isSteam.value ? "Steam 连接" : "打开客户端"),
);

function handleLaunch() {
  if (canLaunch.value) emit("launch", props.server);
}

function copyEndpoint() {
  if (props.server.endpoint)
    emit("copy", props.server.endpoint, "服务器地址已复制");
}
</script>

<template>
  <article
    class="server-card"
    :class="{
      'is-connectable': server.connectable,
      'is-offline': !server.connectable,
    }"
    data-testid="server-card"
  >
    <div class="card-glow" aria-hidden="true"></div>

    <header class="server-header">
      <div class="server-icon-wrap">
        <img
          v-if="currentIcon"
          :src="currentIcon"
          :alt="server.gameName || server.instanceName"
          class="server-icon"
          @error="failedIcons += 1"
        />
        <el-icon v-else class="server-icon-fallback" :size="30"
          ><Picture
        /></el-icon>
      </div>
      <div class="server-heading">
        <div class="heading-topline">
          <span class="game-label">{{
            server.gameName || server.gameCode || "未知游戏"
          }}</span>
          <span
            class="status-pill"
            :class="`status-${statusType(server.status)}`"
          >
            <i class="status-dot" aria-hidden="true"></i>
            {{ server.statusText || server.status }}
          </span>
        </div>
        <h2 :title="server.instanceName">{{ server.instanceName }}</h2>
        <p class="host-line">{{ server.hostName || "未命名主机" }}</p>
      </div>
    </header>

    <p class="server-description">{{ fallbackDescription(server) }}</p>

    <div class="connection-panel">
      <div class="connection-label-row">
        <span class="meta-label">连接地址</span>
        <div class="connection-badges">
          <span
            v-if="server.configuredConnectAddress"
            class="mini-badge is-override"
            >玩家入口覆盖</span
          >
          <span class="mini-badge" :class="{ 'is-steam': isSteam }">
            {{ connectionTypeLabel(server.connectionType) }}
          </span>
        </div>
      </div>
      <div class="endpoint-row">
        <code class="endpoint" data-testid="server-endpoint">{{
          server.endpoint || "地址待配置"
        }}</code>
        <el-button
          v-if="server.endpoint"
          size="small"
          link
          type="primary"
          :icon="CopyDocument"
          :aria-label="`复制地址 ${server.instanceName}`"
          @click="copyEndpoint"
        >
          复制
        </el-button>
      </div>
    </div>

    <div class="runtime-meta">
      <span
        ><el-icon><User /></el-icon>玩家
        <strong>{{ formatPlayerCount(server) }}</strong></span
      >
      <span
        ><el-icon><Connection /></el-icon>{{ labelOf(server.deployType) }}</span
      >
      <span v-if="server.steamAppId" class="appid"
        >AppID {{ server.steamAppId }}</span
      >
    </div>

    <div v-if="server.connectCommand" class="command-box">
      <div class="command-copy">
        <span>连接命令</span>
        <code :title="server.connectCommand">{{ server.connectCommand }}</code>
      </div>
      <el-button
        size="small"
        link
        type="primary"
        :aria-label="`复制命令 ${server.instanceName}`"
        @click="emit('copy', server.connectCommand, '连接命令已复制')"
      >
        复制命令
      </el-button>
    </div>

    <p class="connect-hint" :class="{ 'is-warning': !server.connectable }">
      {{ server.unavailableReason || server.connectHint }}
    </p>

    <footer class="card-actions">
      <a
        v-if="canLaunch"
        :href="server.launchUrl"
        class="launch-button"
        data-testid="launch-server"
        @click="handleLaunch"
      >
        <el-icon><VideoPlay /></el-icon>
        <span>{{ primaryLabel }}</span>
      </a>
      <el-button
        v-else-if="server.connectable"
        type="primary"
        :icon="CopyDocument"
        data-testid="primary-copy-address"
        @click="copyEndpoint"
      >
        复制地址连接
      </el-button>
      <el-button v-else type="info" disabled data-testid="connect-disabled">
        暂不可连接
      </el-button>

      <div class="secondary-actions">
        <el-button
          link
          type="primary"
          :icon="Setting"
          @click="emit('edit', server)"
        >
          连接设置
        </el-button>
        <el-button link type="primary" @click="emit('manage', server)">
          管理实例
        </el-button>
      </div>
    </footer>
  </article>
</template>

<style lang="scss" scoped>
.server-card {
  position: relative;
  display: flex;
  flex-direction: column;
  min-width: 0;
  padding: var(--platform-card-padding);
  overflow: hidden;
  color: var(--platform-text-regular);
  background: var(--platform-surface-1);
  border: 1px solid var(--platform-line);
  border-radius: var(--platform-card-radius);
  box-shadow: var(--platform-card-shadow);
  transition:
    transform var(--el-transition-duration-fast),
    border-color var(--el-transition-duration-fast),
    box-shadow var(--el-transition-duration-fast);

  &.is-connectable:hover {
    border-color: color-mix(
      in srgb,
      var(--platform-cyan) 48%,
      var(--platform-line)
    );
    box-shadow: var(--platform-card-shadow-hover);
    transform: translateY(-2px);
  }

  &.is-offline {
    opacity: 0.72;

    &:hover {
      opacity: 0.9;
    }
  }
}

.card-glow {
  position: absolute;
  inset: 0 auto auto 0;
  width: 100%;
  height: 3px;
  background: linear-gradient(
    90deg,
    transparent,
    var(--platform-line),
    transparent
  );
  pointer-events: none;
}

.is-connectable .card-glow {
  background: linear-gradient(
    90deg,
    transparent,
    var(--platform-cyan),
    transparent
  );
}

.server-header {
  display: flex;
  align-items: flex-start;
  gap: var(--platform-spacing-md);
}

.server-icon-wrap {
  display: flex;
  flex: 0 0 64px;
  align-items: center;
  justify-content: center;
  width: 64px;
  height: 64px;
  overflow: hidden;
  background: var(--platform-surface-2);
  border: 1px solid var(--platform-line);
  border-radius: var(--platform-card-radius);
}

.server-icon {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.server-icon-fallback {
  color: var(--platform-text-muted);
}

.server-heading {
  min-width: 0;
  flex: 1;
}

.heading-topline {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--platform-spacing-sm);
}

.game-label {
  overflow: hidden;
  color: var(--platform-cyan);
  font-size: var(--platform-font-size-xs);
  font-weight: 600;
  letter-spacing: 0.04em;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.status-pill {
  display: inline-flex;
  flex: 0 0 auto;
  align-items: center;
  gap: 6px;
  padding: 3px 8px;
  color: var(--platform-status-stopped);
  font-size: var(--platform-font-size-xs);
  line-height: 1.3;
  background: color-mix(
    in srgb,
    var(--platform-status-stopped) 10%,
    transparent
  );
  border-radius: 999px;
}

.status-success {
  color: var(--platform-status-running);
  background: color-mix(
    in srgb,
    var(--platform-status-running) 12%,
    transparent
  );
}

.status-danger {
  color: var(--platform-status-error);
  background: color-mix(in srgb, var(--platform-status-error) 12%, transparent);
}

.status-warning {
  color: var(--platform-status-deploying);
  background: color-mix(
    in srgb,
    var(--platform-status-deploying) 12%,
    transparent
  );
}

.status-dot {
  width: 6px;
  height: 6px;
  background: currentColor;
  border-radius: 50%;
  box-shadow: 0 0 8px currentColor;
}

h2 {
  margin: 7px 0 4px;
  overflow: hidden;
  color: var(--platform-text-primary);
  font-size: var(--platform-font-size-lg);
  line-height: 1.35;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.host-line {
  margin: 0;
  color: var(--platform-text-muted);
  font-size: var(--platform-font-size-xs);
}

.server-description {
  display: -webkit-box;
  min-height: 63px;
  margin: var(--platform-spacing-md) 0;
  overflow: hidden;
  color: var(--platform-text-secondary);
  font-size: var(--platform-font-size-sm);
  line-height: 1.65;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 3;
}

.connection-panel {
  padding: var(--platform-spacing-sm) var(--platform-spacing-md);
  background: var(--platform-surface-0);
  border: 1px solid var(--platform-line);
  border-radius: var(--el-border-radius-base);
}

.connection-label-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--platform-spacing-sm);
}

.meta-label,
.command-copy span {
  color: var(--platform-text-muted);
  font-size: var(--platform-font-size-xs);
}

.connection-badges {
  display: flex;
  gap: 6px;
}

.mini-badge {
  padding: 1px 6px;
  color: var(--platform-text-secondary);
  font-size: var(--platform-font-size-xs);
  background: var(--platform-surface-2);
  border: 1px solid var(--platform-line);
  border-radius: var(--el-border-radius-small);
}

.mini-badge.is-steam,
.mini-badge.is-override {
  color: var(--platform-cyan);
  border-color: color-mix(
    in srgb,
    var(--platform-cyan) 35%,
    var(--platform-line)
  );
}

.endpoint-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--platform-spacing-sm);
  margin-top: 6px;
}

.endpoint {
  overflow: hidden;
  color: var(--platform-text-primary);
  font-family: var(--platform-font-family-mono);
  font-size: var(--platform-font-size-md);
  font-weight: 600;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.runtime-meta {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--platform-spacing-sm) var(--platform-spacing-md);
  margin: var(--platform-spacing-md) 0 var(--platform-spacing-sm);
  color: var(--platform-text-secondary);
  font-size: var(--platform-font-size-xs);

  span {
    display: inline-flex;
    align-items: center;
    gap: 5px;
  }

  strong {
    color: var(--platform-text-primary);
    font-weight: 600;
  }

  .appid {
    margin-left: auto;
    color: var(--platform-text-muted);
    font-family: var(--platform-font-family-mono);
  }
}

.command-box {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--platform-spacing-sm);
  padding: 7px var(--platform-spacing-sm);
  background: var(--platform-surface-2);
  border-radius: var(--el-border-radius-base);
}

.command-copy {
  display: flex;
  min-width: 0;
  flex-direction: column;
  gap: 2px;

  code {
    overflow: hidden;
    color: var(--platform-text-regular);
    font-family: var(--platform-font-family-mono);
    font-size: var(--platform-font-size-xs);
    text-overflow: ellipsis;
    white-space: nowrap;
  }
}

.connect-hint {
  min-height: 36px;
  margin: var(--platform-spacing-sm) 0 var(--platform-spacing-md);
  color: var(--platform-text-muted);
  font-size: var(--platform-font-size-xs);
  line-height: 1.5;

  &.is-warning {
    color: var(--platform-amber);
  }
}

.card-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: var(--platform-spacing-sm);
  padding-top: var(--platform-spacing-md);
  margin-top: auto;
  border-top: 1px solid var(--platform-line);
}

.launch-button {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 7px;
  min-height: 32px;
  padding: 6px 15px;
  color: var(--platform-surface-0);
  font-size: var(--platform-font-size-base);
  font-weight: 600;
  text-decoration: none;
  cursor: pointer;
  background: var(--platform-cyan);
  border: 1px solid var(--platform-cyan);
  border-radius: var(--el-border-radius-base);
  transition: filter var(--el-transition-duration-fast);

  &:hover {
    color: var(--platform-surface-0);
    filter: brightness(1.08);
  }
}

.secondary-actions {
  display: flex;
  align-items: center;
  gap: 2px;
}

@media (max-width: 640px) {
  .runtime-meta .appid {
    margin-left: 0;
  }

  .card-actions {
    align-items: stretch;
    flex-direction: column;
  }

  .launch-button {
    width: 100%;
  }

  .secondary-actions {
    justify-content: space-between;
  }
}
</style>
