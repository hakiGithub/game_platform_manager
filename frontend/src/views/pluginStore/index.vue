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
import { ElMessage, ElMessageBox } from "element-plus";
import dayjs from "dayjs";
import { useUserStore } from "@/stores/user";
import { getPluginList } from "@/api/plugin";
import { runtimePluginIconCandidates } from "@/utils/pluginIcons";
import {
  createPluginStoreSource,
  deletePluginStoreSource,
  disablePluginStoreSource,
  enablePluginStoreSource,
  getActivePluginStoreOperations,
  getInstalledPluginStorePackages,
  getPluginStoreAssets,
  getPluginStoreInstallPlan,
  getPluginStoreOperation,
  getPluginStoreSources,
  installPluginStoreAsset,
  refreshPluginStoreSource,
  uninstallPluginStorePackage,
  updatePluginStoreSource,
} from "@/api/pluginStore";

const router = useRouter();
const userStore = useUserStore();
const isAdmin = computed(() => userStore.isAdmin);

const sources = ref([]);
const sourcesLoading = ref(false);
const selectedSourceId = ref(null);
const selectedSource = computed(
  () => sources.value.find((s) => s.id === selectedSourceId.value) || null,
);

const assets = ref([]);
const assetsSourceId = ref(null);
const assetsLoading = ref(false);
const assetsError = ref("");
const installed = ref([]);
const installedLoading = ref(false);
// 运行时插件列表只用于把 pluginId 映射到 gameCode，进而取到插件图标与游戏名。
const runtimePlugins = ref([]);
// 记录每张卡片图标已失败的候选数量：宿主高清图标失败后回退插件 JAR 图标，再失败回退占位。
const failedIconCounts = reactive({});

const keyword = ref("");
const prereleaseFilter = ref("all");
const page = ref(1);
const pageSize = ref(20);

const sourceDialogVisible = ref(false);
const sourceSaving = ref(false);
const editingSource = ref(null);
const sourceForm = reactive({
  name: "",
  repoUrl: "",
  token: "",
  clearToken: false,
});
const actionLoading = reactive({});

const operation = ref(null);
const confirmDialogVisible = ref(false);
const confirmBusy = ref(false);
const pendingInstallPlan = ref(null);
const startingAssetId = ref(null);
let pollTimer = null;
let pollInFlight = false;
let pollFailures = 0;
let validationPollTimer = null;
let validationPollInFlight = false;
const finishedOperationIds = new Set();

const filteredAssets = computed(() => {
  const key = keyword.value.trim().toLowerCase();
  return assets.value.filter((row) => {
    if (prereleaseFilter.value === "stable" && row.prerelease) return false;
    if (prereleaseFilter.value === "prerelease" && !row.prerelease)
      return false;
    if (!key) return true;
    const haystack = [
      row.releaseName,
      row.releaseTag,
      row.assetName,
      row.pluginId,
      row.pluginVersion,
      row.pluginName,
      row.pluginClass,
      row.gameCode,
      row.sha256,
      selectedSource.value?.name,
      selectedSource.value?.repoUrl,
    ]
      .filter(Boolean)
      .join(" ")
      .toLowerCase();
    return haystack.includes(key);
  });
});

const total = computed(() => filteredAssets.value.length);
const pagedAssets = computed(() => {
  const start = (page.value - 1) * pageSize.value;
  return filteredAssets.value.slice(start, start + pageSize.value);
});
const operationActive = computed(
  () => !!operation.value && !isTerminal(operation.value.status),
);

const runtimePluginById = computed(() => {
  const map = new Map();
  for (const plugin of runtimePlugins.value) {
    if (plugin?.pluginId) map.set(plugin.pluginId, plugin);
  }
  return map;
});

/**
 * 插件源与已安装商店包合并为一份列表：
 * - 一个源下已安装的插件包各自成卡（通常一源一包），卡片沿用源的校验状态与操作；
 * - 尚未安装的源以“未安装”卡片出现；
 * - 安装台账里 sourceId 已不在源列表中的包作为“来源已移除”卡片保留，仍可卸载。
 * 关联只按 sourceId 进行：源名与 pluginId 不一定相同（如 plugin-7dtd 源安装 plugin-sdtd）。
 */
const pluginEntries = computed(() => {
  const packagesBySource = new Map();
  for (const source of sources.value) packagesBySource.set(source.id, []);
  const orphans = [];
  for (const pkg of installed.value) {
    const list = pkg.sourceId ? packagesBySource.get(pkg.sourceId) : null;
    if (list) {
      list.push(pkg);
    } else {
      orphans.push(pkg);
    }
  }

  const entries = [];
  for (const source of sources.value) {
    const packages = packagesBySource.get(source.id) || [];
    if (!packages.length) {
      entries.push({ key: `source-${source.id}`, source, pkg: null });
      continue;
    }
    for (const pkg of packages) {
      entries.push({
        key: `installed-${pkg.pluginId || pkg.id || source.id}`,
        source,
        pkg,
      });
    }
  }
  for (const pkg of orphans) {
    entries.push({
      key: `installed-${pkg.pluginId || pkg.id}`,
      source: null,
      pkg,
    });
  }
  return entries;
});

watch([keyword, prereleaseFilter, pageSize], () => {
  page.value = 1;
});
watch(total, (count) => {
  const maxPage = Math.max(1, Math.ceil(count / pageSize.value));
  if (page.value > maxPage) page.value = maxPage;
});

function isTerminal(status) {
  return (
    status === "COMPLETED" || status === "FAILED" || status === "CANCELLED"
  );
}

function formatDate(value) {
  if (!value) return "—";
  const date = dayjs(Number(value));
  return date.isValid() ? date.format("YYYY-MM-DD HH:mm") : "—";
}

function formatSize(bytes) {
  if (bytes === null || bytes === undefined || Number(bytes) < 0)
    return "大小未知";
  const value = Number(bytes);
  if (value < 1024) return `${value} B`;
  if (value < 1024 * 1024) return `${(value / 1024).toFixed(1)} KiB`;
  return `${(value / (1024 * 1024)).toFixed(1)} MiB`;
}

function providerLabel(provider) {
  return provider === "GITHUB"
    ? "GitHub"
    : provider === "GITEE"
      ? "Gitee"
      : provider || "未知";
}

function providerTagType(provider) {
  return provider === "GITHUB" ? "info" : "success";
}

function shortSha(sha) {
  return sha ? `${sha.slice(0, 12)}…` : "—";
}

function sourceStatusText(source) {
  if (!source.enabled) return "已禁用";
  if (source.validationStatus === "VALIDATING") {
    return source.validationTotal > 0
      ? `校验中 ${source.validationDone}/${source.validationTotal}`
      : "校验中";
  }
  if (source.validationStatus === "FAILED") return "校验失败";
  if (source.validationStatus === "CANCELLED") return "校验已取消";
  if (source.validationStatus === "READY" && source.lastSuccessAt)
    return "已校验";
  return source.lastSuccessAt ? "已校验（旧配置）" : "未校验";
}

function sourceStatusType(source) {
  if (!source.enabled) return "info";
  if (source.validationStatus === "VALIDATING") return "warning";
  if (source.validationStatus === "FAILED") return "danger";
  if (source.validationStatus === "CANCELLED") return "info";
  return source.validationStatus === "READY" ? "success" : "info";
}

function validationAlertTitle(source) {
  if (source.validationStatus === "CANCELLED") {
    return `${source.validationMessage || "目录校验已取消"}。${
      source.lastSuccessAt ? "当前仍显示上次有效目录。" : "尚未形成有效目录。"
    }`;
  }
  return `最近一次目录校验失败：${source.lastError}。${
    source.lastSuccessAt
      ? "当前仍显示上次有效目录。"
      : "尚未形成有效目录，可重试刷新。"
  }`;
}

function operationStatusLabel(status) {
  return (
    {
      PREPARING: "下载校验中",
      APPLYING: "正在应用",
      COMPLETED: "已完成",
      FAILED: "失败",
      CANCELLED: "已取消",
    }[status] || status
  );
}

function operationStatusType(status) {
  if (status === "COMPLETED") return "success";
  if (status === "FAILED") return "danger";
  if (status === "CANCELLED") return "info";
  return "info";
}

function operationProgressStatus(status) {
  if (status === "FAILED") return "exception";
  if (status === "COMPLETED") return "success";
  return undefined;
}

function runtimeStateLabel(state) {
  if (state === "STARTED") return "运行中";
  if (state === "NOT_LOADED") return "未加载";
  if (state === "FAILED") return "加载失败";
  return state;
}

function runtimeStateType(state) {
  if (state === "STARTED") return "success";
  if (state === "FAILED") return "danger";
  return "info";
}

function entryPluginId(entry) {
  return entry.pkg?.pluginId || entry.source?.name || "";
}

function entryTitle(entry) {
  const runtime = runtimePluginById.value.get(entryPluginId(entry));
  return (
    entry.pkg?.pluginName ||
    runtime?.pluginName ||
    entry.source?.name ||
    entry.pkg?.pluginId ||
    "—"
  );
}

function entryProvider(entry) {
  return entry.source?.provider || entry.pkg?.provider || "";
}

function entryRepoUrl(entry) {
  return entry.source?.repoUrl || entry.pkg?.repoUrl || "";
}

function entryRepoName(entry) {
  if (entry.source?.owner && entry.source?.repo) {
    return `${entry.source.owner}/${entry.source.repo}`;
  }
  return entryRepoUrl(entry).replace(/^https?:\/\/(www\.)?/, "");
}

/**
 * 卡片图标：按运行时插件清单的 gameCode 解析，优先宿主高清图标，
 * 加载失败时逐级回退到插件 JAR 图标；未安装的源或清单缺失时用占位图标。
 */
function entryIconUrl(entry) {
  const gameCode = runtimePluginById.value.get(entryPluginId(entry))?.gameCode;
  const candidates = runtimePluginIconCandidates(gameCode);
  return candidates[failedIconCounts[entry.key] || 0] || "";
}

function handleEntryIconError(entry) {
  failedIconCounts[entry.key] = (failedIconCounts[entry.key] || 0) + 1;
}

function entryRuntimeLabel(entry) {
  if (!entry.pkg) return "未安装";
  return runtimeStateLabel(entry.pkg.runtimeState);
}

function entryRuntimeType(entry) {
  if (!entry.pkg) return "info";
  return runtimeStateType(entry.pkg.runtimeState);
}

function selectEntry(entry) {
  if (entry?.source) selectSource(entry.source);
}

function isRowOperation(assetId) {
  return operation.value?.assetId === assetId;
}

async function fetchSources({ silent = false } = {}) {
  if (!silent) sourcesLoading.value = true;
  try {
    const list = await getPluginStoreSources();
    sources.value = Array.isArray(list) ? list : [];
    const previous = sources.value.find(
      (s) => s.id === selectedSourceId.value && s.enabled,
    );
    const chosen = previous || sources.value.find((s) => s.enabled) || null;
    selectedSourceId.value = chosen?.id || null;
    return chosen;
  } catch (error) {
    if (!silent) ElMessage.error(error.message || "加载插件源列表失败");
    return null;
  } finally {
    if (!silent) sourcesLoading.value = false;
  }
}

async function fetchInstalled() {
  installedLoading.value = true;
  try {
    const list = await getInstalledPluginStorePackages();
    installed.value = Array.isArray(list) ? list : [];
  } catch (error) {
    ElMessage.error(error.message || "加载已安装商店包失败");
  } finally {
    installedLoading.value = false;
  }
}

async function fetchRuntimePlugins() {
  try {
    const list = await getPluginList();
    runtimePlugins.value = Array.isArray(list) ? list : [];
    // 插件状态可能已变化（例如刚安装/卸载），清掉图标加载失败记录以便重试。
    for (const key of Object.keys(failedIconCounts)) delete failedIconCounts[key];
  } catch {
    // 图标与游戏名只是展示增强，运行时列表不可用时继续使用占位图标。
    runtimePlugins.value = [];
  }
}

async function refreshEntries() {
  await fetchSources();
  await Promise.all([
    fetchInstalled(),
    fetchRuntimePlugins(),
    selectedSourceId.value
      ? loadAssets(selectedSourceId.value)
      : Promise.resolve(),
  ]);
  syncValidationPolling();
}

async function loadAssets(sourceId) {
  if (!sourceId) {
    assets.value = [];
    assetsSourceId.value = null;
    assetsError.value = "";
    return;
  }
  if (assetsSourceId.value !== sourceId) {
    assets.value = [];
    assetsError.value = "";
  }
  assetsLoading.value = true;
  try {
    const data = await getPluginStoreAssets(sourceId);
    if (selectedSourceId.value !== sourceId) return;
    assetsSourceId.value = sourceId;
    assets.value = Array.isArray(data?.assets) ? data.assets : [];
    assetsError.value = "";
    if (data?.source) {
      const index = sources.value.findIndex((s) => s.id === data.source.id);
      if (index >= 0) sources.value.splice(index, 1, data.source);
    }
  } catch (error) {
    assetsError.value = error.message || "读取缓存目录失败";
  } finally {
    if (selectedSourceId.value === sourceId) assetsLoading.value = false;
  }
}

async function selectSource(source) {
  if (!source || !source.enabled || assetsLoading.value) return;
  if (
    selectedSourceId.value === source.id &&
    assetsSourceId.value === source.id
  )
    return;
  selectedSourceId.value = source.id;
  page.value = 1;
  await loadAssets(source.id);
}

function openAddSource() {
  editingSource.value = null;
  sourceForm.name = "";
  sourceForm.repoUrl = "";
  sourceForm.token = "";
  sourceForm.clearToken = false;
  sourceDialogVisible.value = true;
}

function openEditSource(source) {
  editingSource.value = source;
  sourceForm.name = source.name || "";
  sourceForm.repoUrl = source.repoUrl || "";
  sourceForm.token = "";
  sourceForm.clearToken = false;
  sourceDialogVisible.value = true;
}

async function saveSource() {
  if (sourceSaving.value) return;
  const repoUrl = sourceForm.repoUrl.trim();
  if (!repoUrl) {
    ElMessage.warning("请填写 GitHub 或 Gitee 仓库完整 HTTPS 地址");
    return;
  }
  sourceSaving.value = true;
  try {
    const wasEditing = !!editingSource.value;
    let saved;
    if (editingSource.value) {
      saved = await updatePluginStoreSource(editingSource.value.id, {
        name: sourceForm.name,
        repoUrl,
        token: sourceForm.clearToken ? null : sourceForm.token || null,
        clearToken: sourceForm.clearToken,
      });
    } else {
      saved = await createPluginStoreSource({
        name: sourceForm.name,
        repoUrl,
        token: sourceForm.token || null,
      });
    }
    sourceDialogVisible.value = false;
    await fetchSources({ silent: true });
    const current = sources.value.find((s) => s.id === saved?.id) || saved;
    if (saved?.id) {
      selectedSourceId.value = saved.id;
      page.value = 1;
      await loadAssets(saved.id);
    } else if (selectedSourceId.value) {
      await loadAssets(selectedSourceId.value);
    }
    if (current?.validationStatus === "VALIDATING") {
      ElMessage.info(
        wasEditing
          ? "插件源已更新，正在重新校验目录"
          : "插件源已添加，正在校验目录",
      );
    } else if (current?.validationStatus === "FAILED") {
      ElMessage.warning(
        current.lastError || "插件源已保存，但目录校验未能启动",
      );
    } else {
      ElMessage.success(wasEditing ? "插件源已更新" : "插件源已添加");
    }
    syncValidationPolling();
  } catch (error) {
    ElMessage.error(error.message || "保存插件源失败，请检查地址、令牌和网络");
  } finally {
    sourceSaving.value = false;
  }
}

async function refreshSource(source) {
  if (!source || actionLoading[`refresh-${source.id}`]) return;
  actionLoading[`refresh-${source.id}`] = true;
  try {
    const updated = await refreshPluginStoreSource(source.id);
    const index = sources.value.findIndex((s) => s.id === updated.id);
    if (index >= 0) sources.value.splice(index, 1, updated);
    if (updated.validationStatus === "VALIDATING") {
      ElMessage.info("已提交目录校验任务，正在检查平台插件包");
      syncValidationPolling();
    } else if (updated.validationStatus === "FAILED") {
      ElMessage.error(updated.lastError || "目录校验任务提交失败");
    } else {
      ElMessage.success("目录校验请求已完成");
    }
  } catch (error) {
    await fetchSources({ silent: true });
    syncValidationPolling();
    ElMessage.error(error.message || "刷新失败，已保留上次有效目录");
  } finally {
    actionLoading[`refresh-${source.id}`] = false;
  }
}

async function toggleSource(source) {
  const key = `toggle-${source.id}`;
  if (actionLoading[key]) return;
  if (source.enabled) {
    try {
      await ElMessageBox.confirm(
        `禁用「${source.name}」后，该源不再显示在可加载列表中，也不会被刷新。已安装的插件包不受影响。`,
        "禁用插件源",
        {
          type: "warning",
          confirmButtonText: "禁用源",
          cancelButtonText: "取消",
        },
      );
    } catch {
      return;
    }
  }
  actionLoading[key] = true;
  try {
    if (source.enabled) {
      await disablePluginStoreSource(source.id);
      ElMessage.success("插件源已禁用，已安装插件不受影响");
    } else {
      await enablePluginStoreSource(source.id);
      ElMessage.success("插件源已启用");
    }
    await fetchSources();
    syncValidationPolling();
    if (selectedSourceId.value) {
      await loadAssets(selectedSourceId.value);
    } else {
      assets.value = [];
      assetsSourceId.value = null;
    }
  } catch (error) {
    ElMessage.error(error.message || "操作插件源失败");
  } finally {
    actionLoading[key] = false;
  }
}

async function removeSource(source) {
  try {
    await ElMessageBox.confirm(
      `删除「${source.name}」只移除源配置和它的目录缓存，不会卸载已经从该源安装的插件。`,
      "删除插件源",
      {
        type: "warning",
        confirmButtonText: "删除源",
        cancelButtonText: "取消",
      },
    );
  } catch {
    return;
  }
  const key = `delete-${source.id}`;
  actionLoading[key] = true;
  try {
    await deletePluginStoreSource(source.id);
    ElMessage.success("插件源已删除");
    await fetchSources();
    syncValidationPolling();
    if (selectedSourceId.value) {
      await loadAssets(selectedSourceId.value);
    } else {
      assets.value = [];
      assetsSourceId.value = null;
    }
  } catch (error) {
    ElMessage.error(error.message || "删除插件源失败");
  } finally {
    actionLoading[key] = false;
  }
}

function clearPollTimer() {
  if (pollTimer) {
    clearInterval(pollTimer);
    pollTimer = null;
  }
  pollInFlight = false;
}

function stopOperationPolling() {
  clearPollTimer();
  pollFailures = 0;
}

function startOperationPolling(op) {
  stopOperationPolling();
  operation.value = op;
  if (isTerminal(op.status)) {
    finishOperation(op);
    return;
  }
  pollTimer = setInterval(pollOperation, 1000);
  pollOperation();
}

function applyOperationUpdate(latest) {
  operation.value = latest;
  if (isTerminal(latest.status)) {
    stopOperationPolling();
    finishOperation(latest);
  }
}

async function pollOperation() {
  if (pollInFlight || !operation.value) return;
  pollInFlight = true;
  const id = operation.value.id;
  try {
    const latest = await getPluginStoreOperation(id);
    if (!operation.value || operation.value.id !== id) return;
    pollFailures = 0;
    applyOperationUpdate(latest);
  } catch {
    pollFailures += 1;
    if (pollFailures >= 5) {
      stopOperationPolling();
      ElMessage.error("无法获取操作状态，请稍后到任务中心查看任务结果");
    }
  } finally {
    pollInFlight = false;
  }
}

async function finishOperation(op) {
  if (finishedOperationIds.has(op.id)) return;
  finishedOperationIds.add(op.id);
  if (op.status === "COMPLETED") {
    ElMessage.success(op.message || "操作已完成");
  } else if (op.status === "CANCELLED") {
    ElMessage.warning(op.message || "操作已取消");
  } else {
    ElMessage.error(op.error || op.message || "操作失败");
  }
  await Promise.all([
    fetchInstalled(),
    fetchSources({ silent: true }),
    fetchRuntimePlugins(),
  ]);
  if (selectedSourceId.value) {
    await loadAssets(selectedSourceId.value);
  }
  syncValidationPolling();
}

async function installAsset(asset) {
  if (!isAdmin.value || operationActive.value || startingAssetId.value) return;
  startingAssetId.value = asset.id;
  try {
    const plan = await getPluginStoreInstallPlan(asset.id);
    if (plan.action === "REPLACES") {
      pendingInstallPlan.value = plan;
      confirmDialogVisible.value = true;
      return;
    }
    await submitInstall(asset.id, plan.fingerprint, false);
  } catch (error) {
    ElMessage.error(error.message || "获取安装计划或提交安装任务失败");
  } finally {
    startingAssetId.value = null;
  }
}

async function submitInstall(assetId, fingerprint, confirmReplace) {
  const op = await installPluginStoreAsset(assetId, {
    confirmReplace,
    confirmationFingerprint: fingerprint,
  });
  ElMessage.info("已提交安装任务，正在下载并复核平台插件包");
  startOperationPolling(op);
}

async function confirmReplace() {
  const plan = pendingInstallPlan.value;
  if (!plan || confirmBusy.value) return;
  confirmBusy.value = true;
  try {
    await submitInstall(plan.asset.id, plan.fingerprint, true);
    confirmDialogVisible.value = false;
    pendingInstallPlan.value = null;
  } catch (error) {
    ElMessage.error(error.message || "确认替换失败，请刷新商店后重试");
  } finally {
    confirmBusy.value = false;
  }
}

function cancelReplace() {
  if (confirmBusy.value) return;
  confirmDialogVisible.value = false;
  pendingInstallPlan.value = null;
}

async function uninstallPackage(row) {
  if (!isAdmin.value || operationActive.value) return;
  try {
    await ElMessageBox.confirm(
      `卸载「${row.pluginId}」会停止并卸载运行时、删除 JAR 和商店台账。插件的业务数据、扩展表数据、历史任务与日志都会保留，定时任务会停用。`,
      "包级卸载",
      {
        type: "warning",
        confirmButtonText: "卸载插件代码",
        cancelButtonText: "取消",
      },
    );
  } catch {
    return;
  }
  try {
    const op = await uninstallPluginStorePackage(row.pluginId);
    ElMessage.info("已提交卸载任务");
    startOperationPolling(op);
  } catch (error) {
    ElMessage.error(error.message || "提交卸载任务失败");
  }
}

function openTask() {
  if (operation.value?.taskId) {
    router.push(`/services/tasks/detail/${operation.value.taskId}`);
  }
}

function stopValidationPolling() {
  if (validationPollTimer) {
    clearInterval(validationPollTimer);
    validationPollTimer = null;
  }
  validationPollInFlight = false;
}

function startValidationPolling() {
  stopValidationPolling();
  validationPollTimer = setInterval(pollValidationSources, 1000);
}

function syncValidationPolling() {
  if (sources.value.some((s) => s.validationStatus === "VALIDATING")) {
    if (!validationPollTimer) startValidationPolling();
  } else {
    stopValidationPolling();
  }
}

async function pollValidationSources() {
  if (validationPollInFlight) return;
  validationPollInFlight = true;
  const before = new Map(
    sources.value.map((source) => [source.id, source.validationStatus]),
  );
  const selectedBefore = selectedSourceId.value;
  try {
    const fetched = await fetchSources({ silent: true });
    if (fetched === null) return;
    let selectedNeedsReload = selectedBefore !== selectedSourceId.value;
    for (const [id, oldStatus] of before.entries()) {
      if (oldStatus !== "VALIDATING") continue;
      const next = sources.value.find((source) => source.id === id);
      if (!next || next.validationStatus === "VALIDATING") continue;
      if (id === selectedSourceId.value) selectedNeedsReload = true;
      if (next.validationStatus === "READY") {
        ElMessage.success(
          `「${next.name}」目录校验完成：有效 ${next.cachedAssetCount} 个，已过滤 ${next.filteredCount} 个`,
        );
      } else if (next.validationStatus === "CANCELLED") {
        ElMessage.warning(
          next.validationMessage || `「${next.name}」目录校验已取消`,
        );
      } else {
        ElMessage.error(
          next.lastError || `「${next.name}」目录校验失败，已保留上次有效目录`,
        );
      }
    }
    if (selectedNeedsReload && selectedSourceId.value) {
      await loadAssets(selectedSourceId.value);
    }
    syncValidationPolling();
  } finally {
    validationPollInFlight = false;
  }
}

async function restoreActiveOperations() {
  if (!isAdmin.value) return;
  try {
    const list = await getActivePluginStoreOperations();
    if (!Array.isArray(list) || !list.length) return;
    startOperationPolling(list[0]);
  } catch {
    // 操作恢复只是体验优化，失败不阻断目录浏览
  }
}

onMounted(async () => {
  await fetchSources();
  await Promise.all([
    fetchInstalled(),
    fetchRuntimePlugins(),
    selectedSourceId.value
      ? loadAssets(selectedSourceId.value)
      : Promise.resolve(),
  ]);
  syncValidationPolling();
  await restoreActiveOperations();
});

onBeforeUnmount(() => {
  stopOperationPolling();
  stopValidationPolling();
});
</script>

<template>
  <div class="page-container plugin-store-page">
    <div class="store-heading">
      <div>
        <h1>插件商店</h1>
        <p>
          登记 GitHub / Gitee 仓库，将 Release 中的 JAR
          资产加载为可安装的平台插件。
        </p>
      </div>
      <el-button v-if="isAdmin" type="primary" @click="openAddSource">
        <el-icon><Plus /></el-icon>
        添加源
      </el-button>
    </div>

    <section class="store-panel plugin-panel">
      <div class="panel-head">
        <div class="panel-heading">
          <h2>插件列表</h2>
          <span class="panel-subtitle">
            {{ sources.length }} 个仓库源 · 已安装 {{ installed.length }} 个 ·
            点击卡片查看下方有效插件包
          </span>
        </div>
        <el-button
          size="small"
          :loading="sourcesLoading || installedLoading"
          @click="refreshEntries"
        >
          <el-icon><Refresh /></el-icon>
          刷新
        </el-button>
      </div>

      <div v-loading="sourcesLoading || installedLoading" class="plugin-grid">
        <el-empty
          v-if="
            !pluginEntries.length && !sourcesLoading && !installedLoading
          "
          description="还没有插件源"
          class="store-empty"
        >
          <el-button v-if="isAdmin" type="primary" @click="openAddSource"
            >添加第一个源</el-button
          >
          <span v-else class="empty-note">请联系管理员添加插件源</span>
        </el-empty>

        <article
          v-for="entry in pluginEntries"
          :key="entry.key"
          class="plugin-card"
          :class="{
            'is-selected': entry.source && selectedSourceId === entry.source.id,
            'is-disabled': entry.source && !entry.source.enabled,
            'is-selectable': entry.source && entry.source.enabled,
            'is-installed': !!entry.pkg,
          }"
          :data-source-id="entry.source?.id"
          :data-plugin-id="entryPluginId(entry)"
          @click="selectEntry(entry)"
        >
          <header class="plugin-card-head">
            <div class="plugin-avatar">
              <img
                v-if="entryIconUrl(entry)"
                :src="entryIconUrl(entry)"
                alt=""
                @error="handleEntryIconError(entry)"
              />
              <el-icon v-else :size="22"><Connection /></el-icon>
            </div>
            <div class="plugin-identity">
              <strong class="plugin-title" :title="entryTitle(entry)">{{
                entryTitle(entry)
              }}</strong>
              <div class="plugin-sub">
                <code class="plugin-id-chip" :title="entryPluginId(entry)">{{
                  entryPluginId(entry)
                }}</code>
                <el-tag
                  size="small"
                  effect="plain"
                  :type="providerTagType(entryProvider(entry))"
                >
                  {{ providerLabel(entryProvider(entry)) }}
                </el-tag>
                <span
                  v-if="!entry.pkg && entry.source"
                  class="plugin-repo"
                  :title="entryRepoUrl(entry)"
                  >{{ entryRepoName(entry) }}</span
                >
                <el-tag
                  v-if="!entry.source"
                  size="small"
                  type="warning"
                  effect="plain"
                  >来源已移除</el-tag
                >
              </div>
            </div>
            <div class="plugin-card-side">
              <el-tag
                size="small"
                :type="entryRuntimeType(entry)"
                effect="dark"
              >
                {{ entryRuntimeLabel(entry) }}
              </el-tag>
              <span
                v-if="entry.source && selectedSourceId === entry.source.id"
                class="source-current"
              >
                <span class="source-current-dot"></span>当前查看
              </span>
            </div>
          </header>

          <dl v-if="entry.pkg" class="plugin-facts">
            <div class="plugin-fact">
              <dt>版本</dt>
              <dd>
                <code>{{ entry.pkg.version }}</code>
              </dd>
            </div>
            <div class="plugin-fact">
              <dt>安装时间</dt>
              <dd>{{ formatDate(entry.pkg.installedAt) }}</dd>
            </div>
            <div class="plugin-fact is-wide">
              <dt>摘要</dt>
              <dd>
                <code :title="entry.pkg.sha256">{{
                  shortSha(entry.pkg.sha256)
                }}</code>
              </dd>
            </div>
            <div class="plugin-fact is-wide">
              <dt>来源</dt>
              <dd class="plugin-source-line">
                <span class="plugin-source-name">{{
                  entry.pkg.sourceName || entry.source?.name || "—"
                }}</span>
                <span
                  class="muted plugin-source-repo"
                  :title="entryRepoUrl(entry)"
                  >{{ entryRepoUrl(entry) || "—" }}</span
                >
                <span class="muted plugin-release-tag"
                  >@ {{ entry.pkg.releaseTag || "—" }}</span
                >
              </dd>
            </div>
          </dl>
          <div v-else class="plugin-install-hint">
            <el-icon :size="16"><Download /></el-icon>
            <span
              >尚未安装此源中的插件包，可在下方“有效插件包”中选择版本安装。</span
            >
          </div>

          <div
            v-if="entry.pkg && !entry.pkg.jarExists"
            class="source-error plugin-error"
          >
            活动 JAR 文件缺失
          </div>

          <template v-if="entry.source">
            <div class="plugin-source-status">
              <el-tag
                size="small"
                :type="sourceStatusType(entry.source)"
                effect="plain"
              >
                {{ sourceStatusText(entry.source) }}
              </el-tag>
              <span>有效 {{ entry.source.cachedAssetCount }}</span>
              <span>已过滤 {{ entry.source.filteredCount }}</span>
              <span
                v-if="entry.source.truncated"
                class="truncate-note"
                title="仅收录最近 100 个已发布 Release"
              >
                仅最近 100 个 Release
              </span>
              <span
                v-if="entry.source.validationTruncated"
                class="truncate-note"
                title="本轮最多检查最近 100 个候选 JAR，其余不计入已过滤"
              >
                校验已截断
              </span>
              <span class="plugin-source-time"
                >上次成功：{{ formatDate(entry.source.lastSuccessAt) }}</span
              >
            </div>

            <el-progress
              v-if="entry.source.validationStatus === 'VALIDATING'"
              :percentage="entry.source.validationProgress || 0"
              :stroke-width="5"
              class="source-progress"
            />

            <details
              v-if="entry.source.filteredGroups?.length"
              class="filtered-details"
              @click.stop
            >
              <summary>查看已过滤 JAR 原因</summary>
              <div
                v-for="group in entry.source.filteredGroups"
                :key="group.reasonCode"
                class="filtered-group"
              >
                <strong>{{ group.reasonMessage }}（{{ group.count }}）</strong>
                <code
                  v-for="name in group.assetNames"
                  :key="name"
                  class="filtered-name"
                  >{{ name }}</code
                >
              </div>
            </details>

            <div
              v-if="
                entry.source.lastError &&
                entry.source.validationStatus !== 'CANCELLED'
              "
              class="source-error"
              :title="entry.source.lastError"
            >
              {{ entry.source.lastError }}
            </div>
          </template>

          <div v-else class="plugin-orphan-note">
            该插件包的来源仓库已不在插件源列表中，仍可查看安装信息或卸载。
          </div>

          <footer v-if="isAdmin" class="plugin-card-actions" @click.stop>
            <el-button
              v-if="entry.pkg"
              type="danger"
              plain
              size="small"
              :disabled="operationActive"
              @click="uninstallPackage(entry.pkg)"
            >
              卸载
            </el-button>
            <div v-if="entry.source" class="plugin-source-actions">
              <el-button
                size="small"
                link
                :loading="actionLoading[`refresh-${entry.source.id}`]"
                :disabled="
                  !entry.source.enabled ||
                  entry.source.validationStatus === 'VALIDATING'
                "
                @click="refreshSource(entry.source)"
              >
                <el-icon><Refresh /></el-icon>
                刷新
              </el-button>
              <el-button size="small" link @click="openEditSource(entry.source)"
                >编辑</el-button
              >
              <el-button
                size="small"
                link
                :loading="actionLoading[`toggle-${entry.source.id}`]"
                @click="toggleSource(entry.source)"
              >
                {{ entry.source.enabled ? "禁用" : "启用" }}
              </el-button>
              <el-button
                size="small"
                link
                type="danger"
                :loading="actionLoading[`delete-${entry.source.id}`]"
                @click="removeSource(entry.source)"
              >
                删除
              </el-button>
            </div>
          </footer>
        </article>
      </div>
    </section>

    <section class="store-panel catalog-panel">
      <template v-if="selectedSource">
        <div class="catalog-toolbar">
          <div class="catalog-title">
            <div class="catalog-title-row">
              <h2>{{ selectedSource.name }} 的有效插件包</h2>
              <el-tag size="small" effect="plain">{{
                providerLabel(selectedSource.provider)
              }}</el-tag>
            </div>
            <span class="panel-subtitle">
              {{ selectedSource.repoUrl }} ·
              仅显示通过平台插件包静态规范校验的 Release JAR
            </span>
          </div>
          <el-button
            v-if="isAdmin"
            :loading="actionLoading[`refresh-${selectedSource.id}`]"
            :disabled="selectedSource.validationStatus === 'VALIDATING'"
            @click="refreshSource(selectedSource)"
          >
            <el-icon><Refresh /></el-icon>
            刷新目录
          </el-button>
        </div>

        <div class="catalog-filters">
          <el-input
            v-model="keyword"
            clearable
            placeholder="搜索插件 ID、名称、gameCode、Release tag 或 JAR 文件名"
            class="keyword-input"
          >
            <template #prefix
              ><el-icon><Search /></el-icon
            ></template>
          </el-input>
          <el-radio-group v-model="prereleaseFilter" size="small">
            <el-radio-button value="all">全部版本</el-radio-button>
            <el-radio-button value="stable">仅正式版</el-radio-button>
            <el-radio-button value="prerelease">仅预发布</el-radio-button>
          </el-radio-group>
        </div>

        <el-alert
          v-if="selectedSource.truncated"
          type="info"
          :closable="false"
          show-icon
          title="该源仅展示最近 100 个已发布 Release，更早版本未收录。"
          class="store-alert"
        />
        <el-alert
          v-if="selectedSource.validationTruncated"
          type="info"
          :closable="false"
          show-icon
          title="本轮校验已截断：最多检查最近 100 个候选 JAR，未检查资产不计入已过滤。"
          class="store-alert"
        />
        <el-alert
          v-if="selectedSource.validationStatus === 'VALIDATING'"
          type="info"
          :closable="false"
          show-icon
          :title="`正在校验目录：已检查 ${selectedSource.validationDone}/${selectedSource.validationTotal} 个候选 JAR。${selectedSource.lastSuccessAt ? '当前仍显示上次有效目录。' : ''}`"
          class="store-alert"
        />
        <el-alert
          v-if="
            selectedSource.lastError &&
            selectedSource.validationStatus !== 'VALIDATING'
          "
          :type="
            selectedSource.validationStatus === 'CANCELLED'
              ? 'info'
              : 'warning'
          "
          :closable="false"
          show-icon
          :title="validationAlertTitle(selectedSource)"
          class="store-alert"
        />

        <div
          v-if="operation"
          class="operation-strip"
          :class="`is-${operation.status.toLowerCase()}`"
        >
          <div class="operation-top">
            <div class="operation-summary">
              <el-tag
                :type="operationStatusType(operation.status)"
                effect="dark"
                size="small"
              >
                {{ operationStatusLabel(operation.status) }}
              </el-tag>
              <span class="operation-text">
                {{
                  operation.action === "UNINSTALL"
                    ? "包级卸载"
                    : "安装 / 切换版本"
                }}：
                {{ operation.message || operation.error || "处理中" }}
              </span>
            </div>
            <el-button
              v-if="operation.taskId"
              link
              type="primary"
              @click="openTask"
              >查看任务中心</el-button
            >
          </div>
          <el-progress
            v-if="operationActive"
            :percentage="operation.progress || 0"
            :status="operationProgressStatus(operation.status)"
            :stroke-width="6"
          />
          <div
            v-if="operation.error && operation.status === 'FAILED'"
            class="operation-error"
          >
            {{ operation.error }}
          </div>
        </div>

        <div v-loading="assetsLoading" class="asset-area">
          <div v-if="pagedAssets.length" class="asset-grid">
            <article
              v-for="row in pagedAssets"
              :key="row.id"
              class="asset-card"
              :class="{ 'is-installed': row.exactInstalled }"
            >
              <header class="asset-head">
                <div class="asset-title">
                  <div class="release-title">
                    <strong class="plugin-id">{{ row.pluginId }}</strong>
                    <el-tag
                      v-if="row.prerelease"
                      size="small"
                      type="warning"
                      effect="plain"
                      >预发布</el-tag
                    >
                  </div>
                  <span class="plugin-name">{{ row.pluginName || "—" }}</span>
                </div>
                <div class="release-meta asset-badges">
                  <el-tag
                    v-if="row.gameCode"
                    size="small"
                    type="success"
                    effect="plain"
                    >{{ row.gameCode }}</el-tag
                  >
                  <span v-else>gameCode 由扩展运行时提供</span>
                  <span>{{ row.hasUi ? "含前端 UI" : "纯后端插件" }}</span>
                </div>
              </header>

              <dl class="asset-facts">
                <div class="asset-fact">
                  <dt>版本 / Release</dt>
                  <dd class="fact-main">
                    <code>{{ row.pluginVersion }}</code>
                    <span class="release-name">{{
                      row.releaseName || row.releaseTag
                    }}</span>
                  </dd>
                  <dd class="fact-sub">
                    <code>{{ row.releaseTag }}</code>
                    <span>{{ formatDate(row.publishedAt) }}</span>
                  </dd>
                </div>
                <div class="asset-fact">
                  <dt>JAR 资产 / 摘要</dt>
                  <dd class="fact-main">
                    <span class="asset-name" :title="row.assetName">{{
                      row.assetName
                    }}</span>
                  </dd>
                  <dd class="fact-sub">
                    <span>{{ formatSize(row.sizeBytes) }}</span>
                    <span aria-hidden="true">·</span>
                    <code :title="row.sha256">{{ shortSha(row.sha256) }}</code>
                  </dd>
                </div>
              </dl>

              <footer class="asset-footer">
                <div class="status-cell">
                  <el-tag
                    v-if="row.exactInstalled"
                    size="small"
                    type="success"
                    effect="plain"
                    >已安装此资产</el-tag
                  >
                  <el-tag
                    v-if="isRowOperation(row.id)"
                    size="small"
                    :type="operationStatusType(operation.status)"
                    effect="dark"
                  >
                    {{ operationStatusLabel(operation.status) }}
                  </el-tag>
                  <span
                    v-if="!row.exactInstalled && !isRowOperation(row.id)"
                    class="muted"
                    >未安装</span
                  >
                </div>
                <el-tooltip
                  v-if="isAdmin"
                  :disabled="!operationActive || isRowOperation(row.id)"
                  content="当前有插件商店操作进行中，请等待完成"
                  placement="top"
                >
                  <span class="asset-action">
                    <el-button
                      type="primary"
                      :loading="startingAssetId === row.id"
                      :disabled="operationActive && !isRowOperation(row.id)"
                      :data-testid="`install-${row.id}`"
                      @click="installAsset(row)"
                    >
                      {{ row.exactInstalled ? "重新安装" : "安装 / 切换" }}
                    </el-button>
                  </span>
                </el-tooltip>
              </footer>
            </article>
          </div>

          <div v-else class="table-empty">
            <template v-if="assetsError">
              <el-icon :size="28"><WarningFilled /></el-icon>
              <strong>读取缓存目录失败</strong>
              <p>{{ assetsError }}</p>
              <el-button size="small" @click="loadAssets(selectedSource.id)"
                >重试</el-button
              >
            </template>
            <template
              v-else-if="
                selectedSource.validationStatus === 'VALIDATING' &&
                !assets.length
              "
            >
              <el-icon :size="28" class="is-loading"><Loading /></el-icon>
              <strong>正在下载并校验平台插件包</strong>
              <p>
                已检查 {{ selectedSource.validationDone }}/{{
                  selectedSource.validationTotal
                }}
                个候选 JAR。只有通过规范校验的有效资产才会出现在列表。
              </p>
              <el-progress
                :percentage="selectedSource.validationProgress || 0"
                :stroke-width="6"
                class="empty-progress"
              />
            </template>
            <template
              v-else-if="
                selectedSource.validationStatus === 'FAILED' && !assets.length
              "
            >
              <el-icon :size="28"><WarningFilled /></el-icon>
              <strong>目录校验失败，尚无有效目录</strong>
              <p>{{ selectedSource.lastError || "请稍后重试刷新" }}</p>
              <el-button
                v-if="isAdmin"
                size="small"
                type="primary"
                @click="refreshSource(selectedSource)"
                >重试校验</el-button
              >
            </template>
            <template
              v-else-if="
                selectedSource.validationStatus === 'CANCELLED' &&
                !assets.length
              "
            >
              <el-icon :size="28"><WarningFilled /></el-icon>
              <strong>目录校验已取消</strong>
              <p>
                {{
                  selectedSource.validationMessage ||
                  "尚未形成有效目录，可稍后刷新。"
                }}
              </p>
              <el-button
                v-if="isAdmin"
                size="small"
                @click="refreshSource(selectedSource)"
                >重新校验</el-button
              >
            </template>
            <template v-else-if="!assetsLoading && !assets.length">
              <el-icon :size="28"><Box /></el-icon>
              <strong>这个源没有符合平台插件包规范的有效资产</strong>
              <p>
                最近 100 个已发布 Release 的候选 JAR 已检查完成，其中
                {{ selectedSource.filteredCount }}
                个被过滤；可在上方插件卡片查看原因。
              </p>
            </template>
            <template v-else-if="!assetsLoading">
              <el-icon :size="28"><Search /></el-icon>
              <strong>没有匹配当前筛选条件的资产</strong>
              <p>调整关键词或版本类型后再试。</p>
            </template>
          </div>
        </div>

        <div v-if="total > 0" class="catalog-footer">
          <span
            >共 {{ total }} 条有效资产 ·
            每条均已通过平台插件包静态规范校验，安装时重新下载复核</span
          >
          <el-pagination
            v-model:current-page="page"
            v-model:page-size="pageSize"
            :page-sizes="[10, 20, 50]"
            :total="total"
            layout="sizes, prev, pager, next"
            size="small"
          />
        </div>
      </template>

      <div v-else class="catalog-empty">
        <el-empty
          :description="
            sources.length
              ? '没有启用的插件源'
              : '先添加一个 GitHub 或 Gitee 仓库源'
          "
        >
          <el-button
            v-if="isAdmin && !sources.length"
            type="primary"
            @click="openAddSource"
          >
            添加第一个源
          </el-button>
          <p class="empty-note">
            添加源后，平台在后台下载候选 JAR
            并按平台插件包静态规范校验；只有有效资产会进入列表。
          </p>
        </el-empty>
      </div>
    </section>

    <el-dialog
      v-model="sourceDialogVisible"
      :title="editingSource ? '编辑插件源' : '添加插件源'"
      width="560px"
      :close-on-click-modal="false"
      destroy-on-close
    >
      <el-form label-position="top" @submit.prevent="saveSource">
        <el-form-item label="显示名称（可选）">
          <el-input
            v-model="sourceForm.name"
            maxlength="100"
            placeholder="例如：官方插件仓库"
            clearable
          />
        </el-form-item>
        <el-form-item label="仓库地址" required>
          <el-input
            v-model="sourceForm.repoUrl"
            placeholder="https://github.com/owner/repo 或 https://gitee.com/owner/repo"
            clearable
          />
          <div class="form-help">
            只接受 GitHub 或 Gitee 仓库根地址；平台按域名识别提供者，不需要填写
            owner/repo 简写。
          </div>
        </el-form-item>
        <el-form-item label="访问令牌（可选）">
          <el-input
            v-model="sourceForm.token"
            type="password"
            show-password
            autocomplete="new-password"
            :disabled="sourceForm.clearToken"
            :placeholder="
              editingSource?.hasToken
                ? '已配置令牌；留空表示保留现有令牌'
                : '公开仓库可留空'
            "
          />
          <div v-if="editingSource?.hasToken" class="token-state">
            <el-tag size="small" type="success" effect="plain"
              >已配置令牌（不会回显）</el-tag
            >
            <el-checkbox v-model="sourceForm.clearToken"
              >清除已保存的令牌</el-checkbox
            >
          </div>
          <div class="form-help">
            令牌只保存在服务端，用于鉴权与提高 API
            频率额度，不会出现在日志、任务详情或接口响应中。
          </div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="sourceSaving" @click="sourceDialogVisible = false"
          >取消</el-button
        >
        <el-button type="primary" :loading="sourceSaving" @click="saveSource">
          {{ editingSource ? "保存并重新校验" : "添加并开始校验" }}
        </el-button>
      </template>
    </el-dialog>

    <el-dialog
      v-model="confirmDialogVisible"
      title="确认替换现有插件"
      width="620px"
      :close-on-click-modal="false"
    >
      <template v-if="pendingInstallPlan">
        <el-alert
          type="warning"
          :closable="false"
          show-icon
          title="目录校验已确认候选是有效平台插件包。确认后才提交安装任务；任务会下载并复核内容与当前状态，再替换并加载。"
        />
        <div class="replace-grid">
          <div class="replace-card">
            <span class="replace-label">现有插件</span>
            <strong>{{ pendingInstallPlan.existing?.pluginId }}</strong>
            <dl>
              <dt>版本</dt>
              <dd>{{ pendingInstallPlan.existing?.version || "未知" }}</dd>
              <dt>类型</dt>
              <dd>
                <el-tag
                  size="small"
                  :type="
                    pendingInstallPlan.existing?.sourceKind === 'LOCAL'
                      ? 'warning'
                      : 'info'
                  "
                  effect="plain"
                >
                  {{
                    pendingInstallPlan.existing?.sourceKind === "LOCAL"
                      ? "本地安装插件"
                      : "商店包"
                  }}
                </el-tag>
              </dd>
              <dt>来源</dt>
              <dd>
                {{
                  pendingInstallPlan.existing?.sourceKind === "LOCAL"
                    ? "手动部署，不在商店台账"
                    : pendingInstallPlan.existing?.sourceName
                }}
              </dd>
              <dt v-if="pendingInstallPlan.existing?.sourceKind === 'STORE'">
                仓库 / Release
              </dt>
              <dd v-if="pendingInstallPlan.existing?.sourceKind === 'STORE'">
                {{ pendingInstallPlan.existing?.repoUrl }} @
                {{ pendingInstallPlan.existing?.releaseTag || "—" }}
              </dd>
              <dt>文件</dt>
              <dd>
                <code>{{ pendingInstallPlan.existing?.jarName }}</code>
              </dd>
            </dl>
          </div>
          <div class="replace-arrow">
            <el-icon :size="24"><Right /></el-icon>
          </div>
          <div class="replace-card is-candidate">
            <span class="replace-label">候选版本</span>
            <strong>{{ pendingInstallPlan.asset?.pluginId }}</strong>
            <dl>
              <dt>版本</dt>
              <dd>
                <code>{{ pendingInstallPlan.asset?.pluginVersion }}</code>
              </dd>
              <dt>名称</dt>
              <dd>{{ pendingInstallPlan.asset?.pluginName || "—" }}</dd>
              <dt>来源</dt>
              <dd>{{ selectedSource?.name || "所选商店源" }}</dd>
              <dt>摘要</dt>
              <dd>
                <code>{{ shortSha(pendingInstallPlan.asset?.sha256) }}</code>
              </dd>
            </dl>
          </div>
        </div>
        <p
          v-if="pendingInstallPlan.existing?.sourceKind === 'LOCAL'"
          class="takeover-note"
        >
          确认后将替换本地版本，并把该插件纳入商店管理；后续版本切换与包级卸载由商店台账追踪。
        </p>
        <p class="replace-footnote">
          点“确认替换”前不会创建安装任务，也不会修改运行时或活动插件目录。任务执行时若发现内容摘要或现有插件状态与计划不一致，会中止且不做替换，要求刷新商店后重新确认。
        </p>
      </template>
      <template #footer>
        <el-button :disabled="confirmBusy" @click="cancelReplace"
          >取消替换</el-button
        >
        <el-button
          type="warning"
          :loading="confirmBusy"
          @click="confirmReplace"
        >
          确认替换
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.plugin-store-page {
  display: flex;
  flex-direction: column;
  gap: 18px;
  min-width: 0;
}

.store-heading,
.panel-head,
.catalog-toolbar,
.operation-top,
.catalog-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
}

.store-heading h1,
.panel-head h2,
.catalog-toolbar h2 {
  margin: 0;
  color: var(--platform-text-primary, var(--el-text-color-primary));
}

.store-heading h1 {
  font-size: 22px;
  font-weight: 650;
}

.store-heading p,
.panel-subtitle {
  margin: 5px 0 0;
  color: var(--platform-text-muted, var(--el-text-color-secondary));
  font-size: 13px;
}

.panel-head h2 {
  font-size: 17px;
  font-weight: 650;
}

.panel-heading {
  min-width: 0;
}

.store-panel {
  min-width: 0;
  padding: 18px 20px 20px;
  background: var(--platform-surface-1, var(--el-bg-color-overlay));
  border: 1px solid var(--platform-line, var(--el-border-color));
  border-radius: 12px;
}

/* ---------- 插件列表（插件源 + 已安装合并卡片） ---------- */
.plugin-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(360px, 1fr));
  gap: 14px;
  align-items: stretch;
  min-height: 120px;
}

.store-empty {
  grid-column: 1 / -1;
}

.plugin-card-head,
.asset-head,
.panel-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.plugin-card {
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-width: 0;
  padding: 16px;
  background: var(--platform-surface-2, var(--el-fill-color-light));
  border: 1px solid var(--platform-line, var(--el-border-color));
  border-radius: 10px;
  transition:
    border-color 0.16s ease,
    box-shadow 0.16s ease,
    background-color 0.16s ease;
}

/* 状态标签固定在卡片右上角，长标题在标题区内换行，不把标签挤到下一行。 */
.plugin-card-head {
  flex-wrap: nowrap;
}

.plugin-card.is-selectable {
  cursor: pointer;
}

.plugin-card.is-selectable:hover {
  border-color: var(--platform-cyan, var(--el-color-primary));
  box-shadow: 0 8px 20px rgba(8, 20, 32, 0.14);
}

.plugin-card.is-selected {
  background: var(--platform-surface-3, var(--el-fill-color));
  border-color: var(--platform-cyan, var(--el-color-primary));
  box-shadow:
    0 0 0 1px var(--platform-cyan, var(--el-color-primary)),
    0 8px 20px rgba(8, 20, 32, 0.14);
}

.plugin-card.is-disabled {
  opacity: 0.72;
}

.plugin-card.is-disabled:hover {
  border-color: var(--platform-line, var(--el-border-color));
  box-shadow: none;
}

.plugin-avatar {
  display: grid;
  flex: 0 0 auto;
  place-items: center;
  width: 44px;
  height: 44px;
  overflow: hidden;
  color: var(--platform-text-muted, var(--el-text-color-secondary));
  background: var(--platform-surface-1, var(--el-bg-color-overlay));
  border: 1px solid var(--platform-line, var(--el-border-color));
  border-radius: 10px;
}

.plugin-avatar img {
  display: block;
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.plugin-identity {
  display: flex;
  flex: 1 1 auto;
  flex-direction: column;
  gap: 5px;
  min-width: 0;
}

.plugin-title {
  color: var(--platform-text-primary, var(--el-text-color-primary));
  font-size: 15px;
  font-weight: 650;
  line-height: 1.4;
  overflow-wrap: anywhere;
  /* 标题较长需要两行时均衡断行，避免第二行只剩一两个字。 */
  text-wrap: balance;
}

.plugin-sub {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  min-width: 0;
  color: var(--platform-text-muted, var(--el-text-color-secondary));
  font-size: 12px;
}

.plugin-id-chip {
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.plugin-repo {
  min-width: 0;
  overflow: hidden;
  font-family: "SF Mono", Consolas, monospace;
  font-size: 11.5px;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.plugin-card-side {
  display: flex;
  flex: 0 0 auto;
  flex-direction: column;
  align-items: flex-end;
  gap: 6px;
}

.source-current {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  color: var(--platform-cyan, var(--el-color-primary));
  font-size: 12px;
  font-weight: 500;
  white-space: nowrap;
}

.source-current-dot {
  width: 6px;
  height: 6px;
  background: currentColor;
  border-radius: 50%;
  box-shadow: 0 0 0 3px rgba(39, 181, 243, 0.16);
}

.plugin-facts {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px 16px;
  margin: 0;
  padding: 12px 14px;
  background: var(--platform-surface-1, var(--el-bg-color-overlay));
  border: 1px solid var(--platform-line, var(--el-border-color));
  border-radius: 8px;
}

.plugin-fact {
  display: flex;
  flex-direction: column;
  gap: 3px;
  min-width: 0;
}

.plugin-fact.is-wide {
  grid-column: 1 / -1;
}

.plugin-fact dt {
  color: var(--platform-text-muted, var(--el-text-color-secondary));
  font-size: 11px;
  letter-spacing: 0.04em;
}

.plugin-fact dd {
  min-width: 0;
  margin: 0;
  color: var(--platform-text-regular, var(--el-text-color-regular));
  font-size: 12.5px;
  line-height: 1.5;
  overflow-wrap: anywhere;
}

.plugin-source-line {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px 8px;
}

.plugin-source-name {
  color: var(--platform-text-regular, var(--el-text-color-regular));
}

.plugin-source-repo {
  word-break: break-all;
}

.plugin-release-tag {
  white-space: nowrap;
}

.plugin-install-hint {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 12px 14px;
  color: var(--platform-text-muted, var(--el-text-color-secondary));
  font-size: 12px;
  line-height: 1.6;
  background: var(--platform-surface-1, var(--el-bg-color-overlay));
  border: 1px dashed var(--platform-line, var(--el-border-color));
  border-radius: 8px;
}

.plugin-install-hint :deep(.el-icon) {
  flex: 0 0 auto;
  margin-top: 2px;
}

.plugin-error {
  margin-top: 0;
}

.plugin-orphan-note {
  color: var(--platform-text-muted, var(--el-text-color-secondary));
  font-size: 12px;
  line-height: 1.6;
}

.plugin-source-status {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 10px;
  color: var(--platform-text-regular, var(--el-text-color-regular));
  font-size: 12px;
}

.plugin-source-time {
  color: var(--platform-text-muted, var(--el-text-color-secondary));
}

.plugin-card-actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px 12px;
  margin-top: auto;
  padding-top: 10px;
  border-top: 1px dashed var(--platform-line, var(--el-border-color-lighter));
  cursor: default;
}

.plugin-source-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 2px 4px;
  margin-left: auto;
}

.plugin-source-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

.source-progress {
  margin-top: 0;
}

.filtered-details {
  width: 100%;
  color: var(--platform-text-muted, var(--el-text-color-secondary));
  font-size: 12px;
}

.filtered-details summary {
  cursor: pointer;
  color: var(--el-color-warning);
  user-select: none;
}

.filtered-group {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 4px;
  margin-top: 8px;
  padding: 8px;
  background: var(--platform-surface-1, var(--el-fill-color-light));
  border: 1px solid var(--platform-line, var(--el-border-color));
  border-radius: 6px;
}

.filtered-group strong {
  color: var(--platform-text-regular, var(--el-text-color-regular));
  font-size: 12px;
  font-weight: 600;
}

.filtered-name {
  max-width: 100%;
  overflow-wrap: anywhere;
}

.source-error {
  display: -webkit-box;
  overflow: hidden;
  color: var(--el-color-danger);
  font-size: 12px;
  line-height: 1.45;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
}

.truncate-note {
  color: var(--el-color-warning);
}

/* ---------- 有效资产（目录）卡片 ---------- */
.catalog-toolbar {
  align-items: flex-start;
}

.catalog-title {
  min-width: 0;
}

.catalog-title-row h2 {
  font-size: 17px;
  font-weight: 650;
}

.panel-subtitle {
  display: inline-block;
  word-break: break-all;
}

.catalog-filters {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
  margin: 16px 0 14px;
}

.keyword-input {
  flex: 0 1 420px;
  max-width: 100%;
}

.store-alert {
  margin-bottom: 10px;
}

.operation-strip {
  margin-bottom: 14px;
  padding: 10px 12px;
  background: var(--platform-surface-2, var(--el-fill-color-light));
  border: 1px solid var(--platform-line, var(--el-border-color));
  border-radius: 8px;
}

.operation-strip.is-failed {
  border-color: var(--el-color-danger-light-5);
}

.operation-strip.is-waiting_confirmation {
  border-color: var(--el-color-warning-light-5);
}

.operation-text {
  color: var(--platform-text-regular, var(--el-text-color-regular));
  font-size: 13px;
}

.operation-strip :deep(.el-progress) {
  margin-top: 8px;
}

.operation-error {
  margin-top: 6px;
  color: var(--el-color-danger);
  font-size: 12px;
  white-space: pre-wrap;
}

.asset-area {
  min-height: 160px;
}

.asset-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(460px, 1fr));
  gap: 14px;
  align-items: stretch;
}

.asset-card {
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-width: 0;
  padding: 16px;
  background: var(--platform-surface-2, var(--el-fill-color-light));
  border: 1px solid var(--platform-line, var(--el-border-color));
  border-radius: 10px;
  transition:
    border-color 0.16s ease,
    box-shadow 0.16s ease;
}

.asset-card:hover {
  border-color: var(--platform-cyan, var(--el-color-primary));
  box-shadow: 0 8px 20px rgba(8, 20, 32, 0.14);
}

.asset-card.is-installed {
  border-color: var(--el-color-success-light-5);
}

.asset-card.is-installed:hover {
  border-color: var(--el-color-success-light-3);
}

.asset-title {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}

.release-title,
.catalog-title-row,
.status-cell,
.token-state {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.asset-badges {
  justify-content: flex-end;
}

.plugin-id {
  color: var(--platform-text-primary, var(--el-text-color-primary));
  font-size: 15px;
  font-weight: 650;
  overflow-wrap: anywhere;
}

.plugin-name {
  color: var(--platform-text-regular, var(--el-text-color-regular));
  font-size: 12.5px;
}

.release-name {
  color: var(--platform-text-primary, var(--el-text-color-primary));
  font-weight: 600;
}

.release-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  color: var(--platform-text-muted, var(--el-text-color-secondary));
  font-size: 12px;
}

code {
  padding: 1px 5px;
  color: var(--platform-text-regular, var(--el-text-color-regular));
  font-family: "SF Mono", Consolas, monospace;
  font-size: 12px;
  background: var(--platform-surface-2, var(--el-fill-color-light));
  border-radius: 3px;
}

.asset-facts {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px 20px;
  margin: 0;
  padding: 12px 14px;
  background: var(--platform-surface-1, var(--el-bg-color-overlay));
  border: 1px solid var(--platform-line, var(--el-border-color));
  border-radius: 8px;
}

.asset-fact {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}

.asset-fact dt {
  color: var(--platform-text-muted, var(--el-text-color-secondary));
  font-size: 11px;
  letter-spacing: 0.04em;
}

.asset-fact dd {
  margin: 0;
  min-width: 0;
}

.fact-main {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  color: var(--platform-text-primary, var(--el-text-color-primary));
  font-size: 13px;
}

.fact-sub {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  color: var(--platform-text-muted, var(--el-text-color-secondary));
  font-size: 12px;
}

.asset-name {
  font-family: "SF Mono", Consolas, monospace;
  font-size: 12px;
  overflow-wrap: anywhere;
}

.asset-size,
.muted {
  color: var(--platform-text-muted, var(--el-text-color-secondary));
  font-size: 12px;
}

.asset-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
  margin-top: auto;
  padding-top: 12px;
  border-top: 1px dashed var(--platform-line, var(--el-border-color-lighter));
}

.asset-footer .status-cell {
  flex: 1 1 auto;
  min-width: 0;
  min-height: 24px;
}

.asset-action {
  display: inline-flex;
  margin-left: auto;
}

.table-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  min-height: 160px;
  padding: 28px 12px;
  color: var(--platform-text-muted, var(--el-text-color-secondary));
  text-align: center;
}

.table-empty strong {
  color: var(--platform-text-primary, var(--el-text-color-primary));
}

.table-empty p {
  max-width: 480px;
  margin: 0;
  font-size: 12px;
  line-height: 1.6;
}

.empty-progress {
  width: min(360px, 100%);
  margin-top: 4px;
}

.catalog-footer {
  align-items: center;
  margin-top: 14px;
  color: var(--platform-text-muted, var(--el-text-color-secondary));
  font-size: 12px;
}

/* ---------- 空状态与弹窗 ---------- */
.catalog-empty {
  padding: 28px 0;
}

.empty-note {
  color: var(--platform-text-muted, var(--el-text-color-secondary));
  font-size: 12px;
}

.form-help {
  margin-top: 6px;
  color: var(--platform-text-muted, var(--el-text-color-secondary));
  font-size: 12px;
  line-height: 1.55;
}

.token-state {
  justify-content: space-between;
  width: 100%;
  margin-top: 8px;
}

.replace-grid {
  display: grid;
  grid-template-columns: 1fr 32px 1fr;
  gap: 10px;
  margin-top: 16px;
}

.replace-card {
  padding: 14px;
  background: var(--platform-surface-2, var(--el-fill-color-light));
  border: 1px solid var(--platform-line, var(--el-border-color));
  border-radius: 6px;
}

.replace-card.is-candidate {
  border-color: var(--el-color-warning-light-3);
}

.replace-label {
  display: block;
  margin-bottom: 8px;
  color: var(--platform-text-muted, var(--el-text-color-secondary));
  font-size: 12px;
}

.replace-card strong {
  color: var(--platform-text-primary, var(--el-text-color-primary));
  font-size: 15px;
}

.replace-card dl {
  display: grid;
  grid-template-columns: 74px minmax(0, 1fr);
  gap: 6px 8px;
  margin: 12px 0 0;
  font-size: 12px;
}

.replace-card dt {
  color: var(--platform-text-muted, var(--el-text-color-secondary));
}

.replace-card dd {
  margin: 0;
  overflow-wrap: anywhere;
  color: var(--platform-text-regular, var(--el-text-color-regular));
}

.replace-arrow {
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--platform-cyan, var(--el-color-primary));
}

.takeover-note {
  margin: 14px 0 0;
  padding: 10px 12px;
  color: var(--el-color-warning-dark-2);
  font-size: 13px;
  line-height: 1.6;
  background: var(--el-color-warning-light-9);
  border-radius: 5px;
}

.replace-footnote {
  margin: 12px 0 0;
  color: var(--platform-text-muted, var(--el-text-color-secondary));
  font-size: 12px;
  line-height: 1.6;
}

@media (max-width: 1100px) {
  .asset-grid {
    grid-template-columns: 1fr;
  }
}

@media (max-width: 900px) {
  .asset-facts {
    grid-template-columns: 1fr;
  }
}

@media (max-width: 720px) {
  .store-heading,
  .catalog-toolbar,
  .catalog-footer {
    align-items: flex-start;
    flex-direction: column;
  }

  .store-panel {
    padding: 16px;
  }

  .plugin-grid {
    grid-template-columns: 1fr;
  }

  .keyword-input {
    flex-basis: 100%;
  }

  .asset-badges {
    justify-content: flex-start;
  }

  .replace-grid {
    grid-template-columns: 1fr;
  }

  .replace-arrow {
    transform: rotate(90deg);
  }
}
</style>
