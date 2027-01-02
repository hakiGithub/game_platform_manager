<script setup>
import { computed, ref, watch } from "vue";
import {
  Connection,
  CopyDocument,
  Picture,
  User,
  VideoPlay,
} from "@element-plus/icons-vue";
import {
  connectionTypeLabel,
  fallbackDescription,
  iconCandidates,
  isSafeLaunchUrl,
} from "@/utils/serverConnect";

const props = defineProps({
  server: { type: Object, required: true },
});
const emit = defineEmits(["copy", "launch"]);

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
  Boolean(props.server.launchUrl && isSafeLaunchUrl(props.server.launchUrl)),
);
const isSteam = computed(() => props.server.connectionType === "steam");
const launchLabel = computed(
  () =>
    props.server.launchLabel ||
    (isSteam.value ? "Steam 一键连接" : "打开客户端"),
);

const playerRatio = computed(() => {
  const max = Number(props.server.maxPlayers);
  const online = Number(props.server.onlinePlayers);
  if (!Number.isFinite(max) || max <= 0 || !Number.isFinite(online)) return 0;
  return Math.min(100, Math.max(0, Math.round((online / max) * 100)));
});

const playerText = computed(() => {
  const online = Number(props.server.onlinePlayers);
  const value = Number.isFinite(online) ? online : 0;
  const max = Number(props.server.maxPlayers);
  return Number.isFinite(max) && max > 0
    ? `${value} / ${max}`
    : `${value} 人在线`;
});

function copyAddress() {
  if (props.server.endpoint)
    emit("copy", props.server.endpoint, "服务器地址已复制");
}
</script>

<template>
  <article class="lobby-card" data-testid="lobby-card">
    <div class="card-accent" aria-hidden="true"></div>

    <header class="card-header">
      <div class="avatar-frame">
        <img
          v-if="currentIcon"
          :src="currentIcon"
          :alt="server.gameName || server.instanceName"
          class="game-avatar"
          @error="failedIcons += 1"
        />
        <el-icon v-else :size="28" class="avatar-placeholder"
          ><Picture
        /></el-icon>
      </div>
      <div class="title-block">
        <div class="game-kicker">
          <span>{{ server.gameName || server.gameCode }}</span>
          <span class="online-badge"><i aria-hidden="true"></i>在线</span>
        </div>
        <h2 :title="server.instanceName">{{ server.instanceName }}</h2>
        <p class="node-line">{{ server.hostName || "联机服务器节点" }}</p>
      </div>
    </header>

    <p class="server-intro">{{ fallbackDescription(server) }}</p>

    <div class="player-row">
      <div class="player-label">
        <span
          ><el-icon><User /></el-icon>当前玩家</span
        >
        <strong>{{ playerText }}</strong>
      </div>
      <div class="player-track" aria-hidden="true">
        <span :style="{ width: `${playerRatio}%` }"></span>
      </div>
    </div>

    <div class="address-box">
      <div class="address-top">
        <span>{{ connectionTypeLabel(server.connectionType) }} · 连接地址</span>
        <button
          type="button"
          class="text-button"
          :aria-label="`复制地址 ${server.instanceName}`"
          @click="copyAddress"
        >
          <el-icon><CopyDocument /></el-icon>复制
        </button>
      </div>
      <code class="endpoint" data-testid="lobby-endpoint">{{
        server.endpoint
      }}</code>
    </div>

    <div v-if="server.connectCommand" class="command-line">
      <span class="command-tag">命令</span>
      <code :title="server.connectCommand">{{ server.connectCommand }}</code>
      <button
        type="button"
        class="text-button"
        :aria-label="`复制命令 ${server.instanceName}`"
        @click="emit('copy', server.connectCommand, '连接命令已复制')"
      >
        复制
      </button>
    </div>

    <p class="connect-tip">{{ server.connectHint }}</p>

    <footer class="action-row">
      <a
        v-if="canLaunch"
        :href="server.launchUrl"
        class="primary-action"
        data-testid="lobby-launch"
        @click="emit('launch', server)"
      >
        <el-icon><VideoPlay /></el-icon>
        {{ launchLabel }}
      </a>
      <button
        v-else
        type="button"
        class="primary-action button-reset"
        data-testid="lobby-primary-copy"
        @click="copyAddress"
      >
        <el-icon><CopyDocument /></el-icon>
        复制地址加入
      </button>

      <button
        v-if="canLaunch"
        type="button"
        class="secondary-action"
        :aria-label="`快捷复制地址 ${server.instanceName}`"
        title="复制服务器地址"
        @click="copyAddress"
      >
        <el-icon><Connection /></el-icon>
      </button>
    </footer>
  </article>
</template>

<style lang="scss" scoped>
.lobby-card {
  position: relative;
  display: flex;
  flex-direction: column;
  min-width: 0;
  padding: var(--platform-spacing-lg);
  overflow: hidden;
  color: var(--platform-text-regular);
  background: linear-gradient(
    160deg,
    var(--platform-surface-2),
    var(--platform-surface-1) 38%
  );
  border: 1px solid var(--platform-line);
  border-radius: var(--platform-card-radius);
  box-shadow: var(--platform-card-shadow);
  transition:
    transform var(--el-transition-duration-fast),
    border-color var(--el-transition-duration-fast),
    box-shadow var(--el-transition-duration-fast);

  &:hover {
    border-color: color-mix(
      in srgb,
      var(--platform-cyan) 52%,
      var(--platform-line)
    );
    box-shadow: var(--platform-card-shadow-hover);
    transform: translateY(-3px);
  }
}

.card-accent {
  position: absolute;
  inset: 0 0 auto;
  height: 3px;
  background: linear-gradient(
    90deg,
    transparent,
    var(--platform-cyan) 45%,
    transparent
  );
}

.card-header {
  display: flex;
  gap: var(--platform-spacing-md);
  align-items: flex-start;
}

.avatar-frame {
  display: flex;
  flex: 0 0 62px;
  align-items: center;
  justify-content: center;
  width: 62px;
  height: 62px;
  overflow: hidden;
  background: var(--platform-surface-0);
  border: 1px solid var(--platform-line);
  border-radius: var(--platform-card-radius);
}

.game-avatar {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.avatar-placeholder {
  color: var(--platform-text-muted);
}

.title-block {
  min-width: 0;
  flex: 1;
}

.game-kicker {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--platform-spacing-sm);
  color: var(--platform-cyan);
  font-size: var(--platform-font-size-xs);
  font-weight: 600;

  > span:first-child {
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
}

.online-badge {
  display: inline-flex;
  flex: 0 0 auto;
  align-items: center;
  gap: 5px;
  color: var(--platform-status-running);

  i {
    width: 6px;
    height: 6px;
    background: currentColor;
    border-radius: 50%;
    box-shadow: 0 0 8px currentColor;
  }
}

h2 {
  margin: 6px 0 4px;
  overflow: hidden;
  color: var(--platform-text-primary);
  font-size: var(--platform-font-size-lg);
  line-height: 1.35;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.node-line {
  margin: 0;
  color: var(--platform-text-muted);
  font-size: var(--platform-font-size-xs);
}

.server-intro {
  display: -webkit-box;
  min-height: 66px;
  margin: var(--platform-spacing-md) 0;
  overflow: hidden;
  color: var(--platform-text-secondary);
  font-size: var(--platform-font-size-sm);
  line-height: 1.65;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 3;
}

.player-row {
  margin-bottom: var(--platform-spacing-md);
}

.player-label {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 6px;
  color: var(--platform-text-muted);
  font-size: var(--platform-font-size-xs);

  span {
    display: inline-flex;
    align-items: center;
    gap: 5px;
  }

  strong {
    color: var(--platform-text-primary);
    font-family: var(--platform-font-family-mono);
    font-size: var(--platform-font-size-sm);
  }
}

.player-track {
  height: 4px;
  overflow: hidden;
  background: var(--platform-surface-0);
  border-radius: 99px;

  span {
    display: block;
    height: 100%;
    background: linear-gradient(
      90deg,
      var(--platform-cyan),
      var(--platform-status-running)
    );
    border-radius: inherit;
    transition: width var(--el-transition-duration);
  }
}

.address-box {
  padding: 10px 12px;
  background: var(--platform-surface-0);
  border: 1px solid var(--platform-line);
  border-radius: var(--el-border-radius-base);
}

.address-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 5px;
  color: var(--platform-text-muted);
  font-size: var(--platform-font-size-xs);
}

.endpoint {
  display: block;
  overflow: hidden;
  color: var(--platform-text-primary);
  font-family: var(--platform-font-family-mono);
  font-size: var(--platform-font-size-md);
  font-weight: 600;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.text-button {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 0;
  color: var(--platform-cyan);
  font: inherit;
  cursor: pointer;
  background: none;
  border: 0;
}

.command-line {
  display: flex;
  align-items: center;
  gap: var(--platform-spacing-sm);
  padding: 8px 10px;
  margin-top: var(--platform-spacing-sm);
  background: color-mix(in srgb, var(--platform-surface-0) 70%, transparent);
  border-radius: var(--el-border-radius-small);

  code {
    min-width: 0;
    flex: 1;
    overflow: hidden;
    color: var(--platform-text-regular);
    font-family: var(--platform-font-family-mono);
    font-size: var(--platform-font-size-xs);
    text-overflow: ellipsis;
    white-space: nowrap;
  }

  .text-button {
    flex: 0 0 auto;
    font-size: var(--platform-font-size-xs);
  }
}

.command-tag {
  color: var(--platform-text-muted);
  font-size: var(--platform-font-size-xs);
}

.connect-tip {
  min-height: 34px;
  margin: var(--platform-spacing-sm) 0 var(--platform-spacing-md);
  color: var(--platform-text-muted);
  font-size: var(--platform-font-size-xs);
  line-height: 1.5;
}

.action-row {
  display: flex;
  gap: 10px;
  align-items: center;
  margin-top: auto;
}

.primary-action {
  display: inline-flex;
  flex: 1;
  align-items: center;
  justify-content: center;
  gap: 7px;
  min-height: 40px;
  padding: 8px 16px;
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

.button-reset {
  font-family: inherit;
}

.secondary-action {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 40px;
  height: 40px;
  color: var(--platform-cyan);
  cursor: pointer;
  background: color-mix(in srgb, var(--platform-cyan) 10%, transparent);
  border: 1px solid
    color-mix(in srgb, var(--platform-cyan) 35%, var(--platform-line));
  border-radius: var(--el-border-radius-base);

  &:hover {
    background: var(--platform-bg-hover);
  }
}
</style>
