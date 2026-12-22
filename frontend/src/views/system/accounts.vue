<template>
  <div class="page-container">
    <el-card shadow="never">
      <template #header>
        <div class="card-header">
          <span>云盘账号</span>
          <div class="header-actions">
            <el-button @click="openAggregators">OpenList 聚合</el-button>
            <el-button type="primary" :loading="loading" @click="openCreate">新增账号</el-button>
          </div>
        </div>
      </template>

      <el-table :data="accounts" v-loading="loading" stripe>
        <el-table-column prop="name" label="账号标识" min-width="120" />
        <el-table-column prop="displayName" label="展示名" min-width="120" />
        <el-table-column prop="providerType" label="网盘" width="110">
          <template #default="{ row }">
            <el-tag size="small">{{ row.providerType }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="source" label="来源" width="130">
          <template #default="{ row }">
            <el-tag :type="row.source === 'OPENLIST_SYNC' ? 'warning' : 'info'" size="small">
              {{ row.source === 'OPENLIST_SYNC' ? 'OpenList 同步' : '手动' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="status" label="状态" width="110">
          <template #default="{ row }">
            <el-tag :type="row.status === 'HEALTHY' ? 'success' : 'danger'" size="small">
              {{ row.status }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="credentialHint" label="凭证" width="110" />
        <el-table-column prop="mountPath" label="挂载点" min-width="160" show-overflow-tooltip />
        <el-table-column label="配额" min-width="170">
          <template #default="{ row }">
            <span v-if="row._quotaLoading">查询中...</span>
            <span v-else-if="row._quotaError" class="quota-error">{{ row._quotaError }}</span>
            <span v-else-if="row._quota">
              {{ formatBytes(row._quota.usedBytes) }} / {{ formatBytes(row._quota.totalBytes) }}
            </span>
            <span v-else class="quota-empty">-</span>
          </template>
        </el-table-column>
        <el-table-column prop="remark" label="备注" min-width="120" show-overflow-tooltip />
        <el-table-column label="操作" width="460" fixed="right">
          <template #default="{ row }">
            <el-button size="small" @click="handleVerify(row)" :loading="row._verifying">探活</el-button>
            <el-button size="small" @click="openQuota(row)" :loading="row._quotaLoading">配额</el-button>
            <el-button size="small" @click="openEdit(row)">编辑</el-button>
            <el-button size="small" :disabled="row.source === 'OPENLIST_SYNC'"
                       :title="row.source === 'OPENLIST_SYNC' ? '同步账号的起始目录跟随 OpenList 根文件夹' : ''"
                       @click="openRootDir(row)">起始目录</el-button>
            <el-button size="small" :disabled="row.source === 'OPENLIST_SYNC'"
                       :title="row.source === 'OPENLIST_SYNC' ? '同步账号凭证由 OpenList 侧维护' : ''"
                       @click="openCredential(row)">重贴凭证</el-button>
            <el-button size="small" type="danger" @click="handleDelete(row)">删除</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="暂无云盘账号" :image-size="80" />
        </template>
      </el-table>
    </el-card>

    <!-- 新增账号 -->
    <el-dialog v-model="createVisible" title="新增云盘账号" width="560px">
      <el-form ref="createFormRef" :model="createForm" :rules="createRules" label-width="90px">
        <el-form-item label="网盘" prop="providerType">
          <el-select v-model="createForm.providerType" placeholder="选择网盘" style="width: 100%"
                     @change="onProviderChange">
            <el-option v-for="p in providers" :key="p.type" :value="p.type" :label="p.displayName || p.type" />
          </el-select>
        </el-form-item>
        <el-form-item label="账号标识" prop="name">
          <el-input v-model="createForm.name" placeholder="小写字母/数字/连字符，如 quark-main" />
        </el-form-item>
        <el-form-item label="展示名" prop="displayName">
          <el-input v-model="createForm.displayName" placeholder="可空，缺省用账号标识" />
        </el-form-item>
        <el-form-item v-for="f in currentFields" :key="f.name" :label="f.label"
                      :required="f.required">
          <el-input v-model="createForm.settings[f.name]" :type="f.secret ? 'password' : 'text'"
                    show-password autocomplete="new-password" :placeholder="f.hint || f.label" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="createForm.remark" placeholder="可空" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="handleCreate">保存并验证</el-button>
      </template>
    </el-dialog>

    <!-- 重贴凭证（仅凭证类字段；起始目录等其他字段由后端保留原值） -->
    <el-dialog v-model="credentialVisible" title="重贴凭证" width="560px">
      <el-alert type="info" :closable="false" show-icon style="margin-bottom: 12px"
                :title="`账号 ${credentialTarget?.name}（${credentialTarget?.providerType}）凭证过期后在此重新粘贴，起始目录保持不变`" />
      <el-form label-width="90px">
        <el-form-item v-for="f in credentialFields" :key="f.name" :label="f.label" :required="f.required">
          <el-input v-model="credentialForm[f.name]" :type="f.secret ? 'password' : 'text'"
                    show-password autocomplete="new-password" :placeholder="f.hint || f.label" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="credentialVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="handleCredential">保存并验证</el-button>
      </template>
    </el-dialog>

    <!-- 通用编辑（仅展示信息，不动凭证） -->
    <el-dialog v-model="editVisible" title="编辑云盘账号" width="520px">
      <el-alert type="info" :closable="false" show-icon style="margin-bottom: 12px"
                :title="`账号 ${editTarget?.name}（${editTarget?.providerType}）凭证不会在此处回显或修改`" />
      <el-form label-width="90px">
        <el-form-item label="展示名">
          <el-input v-model="editForm.displayName" placeholder="可空，缺省用账号标识" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="editForm.remark" placeholder="可空" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="handleEdit">保存</el-button>
      </template>
    </el-dialog>

    <!-- 起始目录（懒加载目录树，ADR-0024 增补） -->
    <el-dialog v-model="rootDirVisible" title="选择起始目录" width="560px">
      <el-alert type="warning" :closable="false" show-icon style="margin-bottom: 12px"
                title="切换后路径命名空间随之变化，该账号已转存的产物需按新目录重新寻址/转存" />
      <el-form label-width="90px">
        <el-form-item label="目录">
          <el-cascader v-model="rootDirSelection" :props="rootDirProps" style="width: 100%"
                       placeholder="逐级选择，可选任意层级" clearable />
        </el-form-item>
        <el-form-item label="当前值">
          <el-input v-model="rootDirValue" placeholder="（选择目录后自动回填，也可手输）" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="rootDirVisible = false">取消</el-button>
        <el-button type="primary" :loading="rootDirSubmitting" @click="handleApplyRootDir">应用</el-button>
      </template>
    </el-dialog>

    <!-- OpenList 聚合实例管理（clp-sdk Aggregator / OpenListSync） -->
    <el-dialog v-model="aggVisible" title="OpenList 聚合实例" width="1020px">
      <div class="agg-toolbar">
        <span class="agg-hint">聚合实例凭证只进不出；可从 OpenList 存储一键同步直连账号与挂载（起始目录跟随 OpenList 根文件夹）。</span>
        <el-button type="primary" size="small" @click="openAggForm()">新增聚合</el-button>
      </div>
      <el-table :data="aggregators" v-loading="aggLoading" stripe size="small">
        <el-table-column label="名称 / 实例 ID" min-width="210">
          <template #default="{ row }">
            <div>{{ row.name }}</div>
            <div class="agg-id">{{ row.id }}</div>
          </template>
        </el-table-column>
        <el-table-column prop="type" label="类型" width="95" />
        <el-table-column prop="baseUrl" label="管理地址" min-width="170" show-overflow-tooltip />
        <el-table-column label="定时同步" min-width="130">
          <template #default="{ row }">
            <span v-if="row.syncCron" class="mono">{{ row.syncCron }}</span>
            <span v-else class="quota-empty">未开启</span>
          </template>
        </el-table-column>
        <el-table-column label="上次同步" min-width="160">
          <template #default="{ row }">
            <span v-if="row.lastSyncedAt">{{ formatTime(row.lastSyncedAt) }}</span>
            <span v-else class="quota-empty">-</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="290" fixed="right">
          <template #default="{ row }">
            <el-button size="small" :loading="row._syncing" @click="handleAggSync(row)">立即同步</el-button>
            <el-button size="small" @click="handleAggCron(row)">定时</el-button>
            <el-button size="small" @click="openAggForm(row)">编辑</el-button>
            <el-button size="small" type="danger" @click="handleAggDelete(row)">删除</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty description="暂无 OpenList 聚合实例" :image-size="70" />
        </template>
      </el-table>
      <template #footer>
        <el-button @click="aggVisible = false">关闭</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="aggFormVisible" :title="aggForm.id ? '编辑聚合连接' : '新增聚合实例'" width="540px" append-to-body>
      <el-form label-width="95px">
        <el-form-item v-if="!aggForm.id" label="名称" required>
          <el-input v-model="aggForm.name" placeholder="如 local-openlist" />
        </el-form-item>
        <el-form-item v-if="!aggForm.id" label="类型" required>
          <el-input v-model="aggForm.type" placeholder="openlist" />
        </el-form-item>
        <el-form-item label="管理地址" required>
          <el-input v-model="aggForm.baseUrl" placeholder="http://127.0.0.1:5244" />
        </el-form-item>
        <el-form-item label="用户名" required>
          <el-input v-model="aggForm.username" autocomplete="off" />
        </el-form-item>
        <el-form-item label="密码" required>
          <el-input v-model="aggForm.password" type="password" show-password autocomplete="new-password" />
        </el-form-item>
        <el-alert v-if="aggForm.id" type="info" :closable="false" show-icon
                  title="编辑连接需要重新填写管理用户名与密码（后端不回显凭证）" />
      </el-form>
      <template #footer>
        <el-button @click="aggFormVisible = false">取消</el-button>
        <el-button type="primary" :loading="aggSubmitting" @click="handleAggSave">保存</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { ref, reactive, computed, onMounted, h } from "vue";
import { ElMessage, ElMessageBox } from "element-plus";
import {
  listCloudAccounts,
  createCloudAccount,
  replaceCloudCredential,
  deleteCloudAccount,
  verifyCloudAccount,
  getCloudQuota,
  listCloudProviders,
  listAccountFolders,
  setAccountRootDir,
  updateCloudAccount,
  listCloudAggregators,
  createCloudAggregator,
  updateCloudAggregatorConnection,
  updateCloudAggregatorSyncCron,
  deleteCloudAggregator,
  syncCloudAggregator,
} from "@/api/cloud";

const loading = ref(false);
const submitting = ref(false);
const accounts = ref([]);
const providers = ref([]);

const createVisible = ref(false);
const createFormRef = ref(null);
const createForm = reactive({ providerType: "", name: "", displayName: "", remark: "", settings: {} });
const createRules = {
  name: [{ required: true, message: "请输入账号标识", trigger: "blur" }],
  providerType: [{ required: true, message: "请选择网盘", trigger: "change" }],
};

const credentialVisible = ref(false);
const credentialTarget = ref(null);
const credentialForm = reactive({});

const editVisible = ref(false);
const editTarget = ref(null);
const editForm = reactive({ displayName: "", remark: "" });

const currentFields = computed(
  () => providers.value.find((p) => p.type === createForm.providerType)?.fields || []
);
const credentialFields = computed(
  () => (providers.value.find((p) => p.type === credentialTarget.value?.providerType)?.fields || [])
    .filter((f) => f.secret)
);

// ===== 起始目录（懒加载级联，ADR-0024 增补） =====
const rootDirVisible = ref(false);
const rootDirSubmitting = ref(false);
const rootDirTarget = ref(null);
const rootDirSelection = ref([]);
const rootDirValue = ref("");
const rootDirIdBased = ref(false);

const rootDirProps = {
  lazy: true,
  checkStrictly: true,
  lazyLoad: async (node, resolve) => {
    try {
      const path = node.level === 0 ? "/" : node.data.path;
      const res = await listAccountFolders(rootDirTarget.value?.name, path);
      rootDirIdBased.value = !!res.idBased;
      const items = (res.folders || []).map((f) => ({
        value: f.value,
        label: f.name,
        path: f.path,
        leaf: false,
      }));
      if (node.level === 0) {
        // 根节点自身可选（整盘）：浏览与提交都按账号内路径寻址
        items.unshift({ value: "/", label: "（根目录/整盘）", path: "/", leaf: true });
      }
      resolve(items);
    } catch (e) {
      ElMessage.error("目录浏览失败（凭证可能失效）：" + (e.message || e));
      resolve([]);
    }
  },
};

function openRootDir(row) {
  if (row.source === "OPENLIST_SYNC") {
    ElMessage.warning("同步账号的起始目录跟随 OpenList 根文件夹，请在 OpenList 侧调整后重新同步");
    return;
  }
  rootDirTarget.value = row;
  rootDirSelection.value = [];
  rootDirValue.value = "";
  rootDirVisible.value = true;
}

async function handleApplyRootDir() {
  const sel = rootDirSelection.value;
  const finalValue = Array.isArray(sel) ? sel[sel.length - 1] : (sel || rootDirValue.value);
  if (!finalValue || !String(finalValue).trim()) {
    ElMessage.warning("请选择目录或手输起始目录值");
    return;
  }
  rootDirSubmitting.value = true;
  try {
    await setAccountRootDir(rootDirTarget.value.name, String(finalValue).trim());
    ElMessage.success("起始目录已应用，默认挂载已重建");
    rootDirVisible.value = false;
    await load();
  } catch (e) {
    ElMessage.error(e.message || "应用失败");
  } finally {
    rootDirSubmitting.value = false;
  }
}

async function load() {
  loading.value = true;
  try {
    const [accRes, provRes] = await Promise.all([listCloudAccounts(), listCloudProviders()]);
    // 主前端 request 拦截器已解包 Result.data，直接就是数组
    accounts.value = (accRes || []).map((row) => ({
      ...row,
      _quota: null,
      _quotaLoading: false,
      _quotaError: "",
    }));
    providers.value = provRes || [];
    loadQuotas(accounts.value);
  } catch (e) {
    ElMessage.error(e.message || "加载失败");
  } finally {
    loading.value = false;
  }
}

function formatBytes(bytes) {
  const value = Number(bytes) || 0;
  if (value < 1024) return `${value} B`;
  if (value < 1024 * 1024) return `${(value / 1024).toFixed(1)} KB`;
  if (value < 1024 * 1024 * 1024) return `${(value / 1024 / 1024).toFixed(1)} MB`;
  return `${(value / 1024 / 1024 / 1024).toFixed(2)} GB`;
}

async function loadQuota(row) {
  row._quotaLoading = true;
  row._quotaError = "";
  try {
    row._quota = await getCloudQuota(row.name);
  } catch (e) {
    row._quotaError = e.message || "查询失败";
  } finally {
    row._quotaLoading = false;
  }
}

function loadQuotas(rows) {
  rows.forEach((row) => {
    void loadQuota(row);
  });
}

function openQuota(row) {
  return loadQuota(row);
}

function openEdit(row) {
  editTarget.value = row;
  editForm.displayName = row.displayName || "";
  editForm.remark = row.remark || "";
  editVisible.value = true;
}

async function handleEdit() {
  submitting.value = true;
  try {
    await updateCloudAccount(editTarget.value.name, {
      displayName: editForm.displayName,
      remark: editForm.remark,
    });
    ElMessage.success("账号信息已更新");
    editVisible.value = false;
    await load();
  } catch (e) {
    ElMessage.error(e.message || "更新失败");
  } finally {
    submitting.value = false;
  }
}

function openCreate() {
  createForm.providerType = "";
  createForm.name = "";
  createForm.displayName = "";
  createForm.remark = "";
  createForm.settings = {};
  createVisible.value = true;
}

function onProviderChange() {
  createForm.settings = {};
}

function buildSettingsJson(fields, form) {
  const obj = {};
  for (const f of fields) {
    const v = form[f.name];
    if (v !== undefined && v !== "") obj[f.name] = v;
  }
  return JSON.stringify(obj);
}

async function handleCreate() {
  await createFormRef.value?.validate();
  submitting.value = true;
  try {
    await createCloudAccount({
      name: createForm.name.trim(),
      providerType: createForm.providerType,
      settingsJson: buildSettingsJson(currentFields.value, createForm.settings),
      displayName: createForm.displayName || undefined,
      remark: createForm.remark || undefined,
    });
    ElMessage.success("账号已添加并验证通过");
    createVisible.value = false;
    await load();
  } catch (e) {
    ElMessage.error(e.message || "添加失败（凭证无效或网盘不可达）");
  } finally {
    submitting.value = false;
  }
}

function openCredential(row) {
  if (row.source === "OPENLIST_SYNC") {
    ElMessage.warning("同步账号的凭证由 OpenList 侧维护，不可在平台内重贴");
    return;
  }
  credentialTarget.value = row;
  Object.keys(credentialForm).forEach((k) => delete credentialForm[k]);
  credentialVisible.value = true;
}

async function handleCredential() {
  submitting.value = true;
  try {
    await replaceCloudCredential(
      credentialTarget.value.name,
      buildSettingsJson(credentialFields.value, credentialForm)
    );
    ElMessage.success("凭证已更新");
    credentialVisible.value = false;
    await load();
  } catch (e) {
    ElMessage.error(e.message || "更新失败");
  } finally {
    submitting.value = false;
  }
}

async function handleVerify(row) {
  row._verifying = true;
  try {
    await verifyCloudAccount(row.name);
    ElMessage.success("探活通过");
    await load();
  } catch (e) {
    ElMessage.error(e.message || "探活失败");
  } finally {
    row._verifying = false;
  }
}

async function handleDelete(row) {
  await ElMessageBox.confirm(`确定删除云盘账号「${row.displayName || row.name}」？`, "删除确认", {
    type: "warning",
  });
  await deleteCloudAccount(row.name);
  ElMessage.success("已删除");
  await load();
}

// ===== OpenList 聚合实例管理 =====
const aggVisible = ref(false);
const aggLoading = ref(false);
const aggregators = ref([]);
const aggFormVisible = ref(false);
const aggSubmitting = ref(false);
const aggForm = reactive({
  id: "",
  name: "",
  type: "openlist",
  baseUrl: "",
  username: "",
  password: "",
});

async function loadAggregators() {
  aggLoading.value = true;
  try {
    const rows = await listCloudAggregators();
    aggregators.value = (rows || []).map((row) => ({ ...row, _syncing: false }));
  } catch (e) {
    ElMessage.error(e.message || "加载聚合实例失败");
  } finally {
    aggLoading.value = false;
  }
}

async function openAggregators() {
  aggVisible.value = true;
  await loadAggregators();
}

function openAggForm(row) {
  aggForm.id = row?.id || "";
  aggForm.name = row?.name || "";
  aggForm.type = row?.type || "openlist";
  aggForm.baseUrl = row?.baseUrl || "";
  aggForm.username = "";
  aggForm.password = "";
  aggFormVisible.value = true;
}

async function handleAggSave() {
  if (!aggForm.baseUrl.trim()) {
    ElMessage.warning("请填写 OpenList 管理地址");
    return;
  }
  if (!aggForm.id && (!aggForm.name.trim() || !aggForm.type.trim())) {
    ElMessage.warning("请填写聚合名称与类型");
    return;
  }
  if (!aggForm.username || !aggForm.password) {
    ElMessage.warning("请填写 OpenList 管理用户名与密码");
    return;
  }
  aggSubmitting.value = true;
  try {
    if (aggForm.id) {
      await updateCloudAggregatorConnection(aggForm.id, {
        baseUrl: aggForm.baseUrl.trim(),
        username: aggForm.username,
        password: aggForm.password,
      });
      ElMessage.success("聚合连接已更新");
    } else {
      await createCloudAggregator({
        name: aggForm.name.trim(),
        type: aggForm.type.trim(),
        baseUrl: aggForm.baseUrl.trim(),
        username: aggForm.username,
        password: aggForm.password,
      });
      ElMessage.success("聚合实例已新增");
    }
    aggFormVisible.value = false;
    await loadAggregators();
  } catch (e) {
    ElMessage.error(e.message || "保存失败");
  } finally {
    aggSubmitting.value = false;
  }
}

async function handleAggSync(row) {
  row._syncing = true;
  try {
    const report = await syncCloudAggregator(row.id);
    const r = report || {};
    const lines = (r.results || [])
      .slice(0, 20)
      .map((item) => {
        const target = item.mountPath || item.openlistMountPath || "";
        const detail = item.reason || item.mountNote || item.healthReason || "";
        return `${item.action || "?"} ${target}${detail ? " — " + detail : ""}`;
      });
    const more = (r.results || []).length > 20 ? `\n…还有 ${r.results.length - 20} 条` : "";
    const summary = `扫描 ${r.scanned ?? 0} · 新建 ${r.created ?? 0} · 更新 ${r.updated ?? 0} · 跳过 ${r.skipped ?? 0} · 失败 ${r.failed ?? 0}`;
    ElMessageBox.alert(h("div", {
      style: "white-space: pre-wrap; max-height: 55vh; overflow: auto;",
    }, `${summary}\n\n${lines.join("\n")}${more}`), "OpenList 同步结果", {
      confirmButtonText: "知道了",
    }).catch(() => {});
    await load();
  } catch (e) {
    ElMessage.error(e.message || "OpenList 同步失败");
  } finally {
    row._syncing = false;
  }
}

async function handleAggCron(row) {
  try {
    const { value } = await ElMessageBox.prompt(
      "支持 5 字段（分 时 日 月 周）或 6 字段（秒 分 时 日 月 周）cron；留空关闭定时同步",
      "定时同步周期",
      {
        inputValue: row.syncCron || "",
        inputPlaceholder: "*/30 * * * *",
        confirmButtonText: "保存",
        cancelButtonText: "取消",
      },
    );
    await updateCloudAggregatorSyncCron(row.id, (value || "").trim());
    ElMessage.success((value || "").trim() ? "定时同步已设置" : "已关闭定时同步");
    await loadAggregators();
  } catch (e) {
    if (e !== "cancel" && e !== "close") {
      ElMessage.error(e.message || "更新定时同步失败");
    }
  }
}

async function handleAggDelete(row) {
  try {
    await ElMessageBox.confirm(`确定删除 OpenList 聚合「${row.name}」？`, "删除确认", {
      type: "warning",
    });
    await deleteCloudAggregator(row.id);
    ElMessage.success("聚合实例已删除");
    await loadAggregators();
  } catch (e) {
    if (e !== "cancel" && e !== "close") {
      ElMessage.error(e.message || "删除失败");
    }
  }
}

function formatTime(value) {
  if (!value) return "-";
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? value : date.toLocaleString();
}

onMounted(load);
</script>

<style scoped>
.card-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.header-actions {
  display: flex;
  gap: 8px;
}

.agg-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 12px;
}

.agg-hint {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}

.agg-id {
  color: var(--el-text-color-secondary);
  font-family: monospace;
  font-size: 11px;
  word-break: break-all;
}

.mono {
  font-family: monospace;
}

.quota-empty {
  color: var(--el-text-color-placeholder);
}

.quota-error {
  color: var(--el-color-danger);
  font-size: 12px;
}
</style>
