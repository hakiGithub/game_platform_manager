<template>
  <el-dialog
    v-model="visible"
    title="识别为游戏实例"
    width="680px"
    :close-on-click-modal="false"
    @open="onOpen"
  >
    <div v-loading="loading">
      <el-alert
        type="info"
        :closable="false"
        show-icon
        style="margin-bottom: 16px"
      >
        <template #title>
          将容器「{{ container?.containerName }}」纳管为平台实例：不重新部署，
          仅创建实例记录并绑定容器，之后可在实例页启停与监控。
        </template>
      </el-alert>

      <el-form :model="form" label-width="90px">
        <el-form-item label="实例名称" required>
          <el-input v-model="form.instanceName" placeholder="同主机内唯一" />
        </el-form-item>

        <el-form-item label="游戏" required>
          <el-select
            v-model="form.gameId"
            filterable
            placeholder="选择游戏元数据"
            style="width: 100%"
            @change="onGameChange"
          >
            <el-option
              v-for="g in games"
              :key="g.id"
              :label="`${g.gameName} (${g.gameCode})`"
              :value="g.id"
            />
          </el-select>
          <div v-if="guessed" class="guess-tip">已按镜像名自动预选，可修改</div>
        </el-form-item>

        <el-form-item label="部署方式">
          <el-tag v-if="resolvedDeployType" size="small">{{
            resolvedDeployType
          }}</el-tag>
          <span v-else class="field-tip">选择游戏后按游戏元数据自动判定</span>
        </el-form-item>

        <template v-if="resolvedDeployType === 'docker-compose'">
          <el-divider content-position="left">Compose 信息</el-divider>
          <el-form-item label="项目名" required>
            <el-input
              v-model="form.projectName"
              placeholder="com.docker.compose.project"
            />
          </el-form-item>
          <el-form-item label="工作目录" required>
            <el-input
              v-model="form.workDir"
              placeholder="容器 compose 的工作目录"
            />
          </el-form-item>
          <el-form-item label="服务名">
            <el-input v-model="form.serviceName" placeholder="可选" />
          </el-form-item>
        </template>

        <template v-if="deployVariables.length > 0 && !loadingDeployConfig">
          <el-divider content-position="left">实例配置</el-divider>
          <div v-loading="loadingDeployConfig">
            <DeployVariableForm
              ref="variableFormRef"
              v-model="deployVariablesValues"
              :variables="deployVariables"
            />
          </div>
        </template>

        <el-form-item label="备注">
          <el-input v-model="form.remark" placeholder="可选" />
        </el-form-item>
      </el-form>
    </div>

    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button
        type="primary"
        :loading="submitting"
        :disabled="!canSubmit"
        @click="onSubmit"
      >
        认领
      </el-button>
    </template>
  </el-dialog>
</template>

<script setup>
import { ref, computed } from "vue";
import { ElMessage } from "element-plus";
import { adoptContainer, getContainerDetail } from "@/api/docker";
import { getDeployConfig, getGameList } from "@/api/game";
import DeployVariableForm from "@/components/DeployVariableForm.vue";
import { allDeployTypes } from "@/utils/deployType";

const props = defineProps({
  modelValue: { type: Boolean, default: false },
  hostId: { type: Number, default: null },
  container: { type: Object, default: null },
});

const emit = defineEmits(["update:modelValue", "adopted"]);

const visible = computed({
  get: () => props.modelValue,
  set: (v) => emit("update:modelValue", v),
});

const loading = ref(false);
const submitting = ref(false);
const games = ref([]);
const containerDetail = ref(null);
const guessed = ref(false);
const deployVariables = ref([]);
const deployVariablesValues = ref({});
const loadingDeployConfig = ref(false);
const variableFormRef = ref(null);
let deployConfigRequestId = 0;

const form = ref({
  instanceName: "",
  gameId: null,
  projectName: "",
  workDir: "",
  serviceName: "",
  remark: "",
  databaseConfig: null,
  defaultGamePort: null,
});

/** 可认领的 deployType 探测顺序（能力来自 utils/deployType，与后端 ADR-0023 一致） */
const ADOPTABLE_ORDER = allDeployTypes()
  .filter((entry) => entry.adoptable)
  .map((entry) => entry.type);

const selectedGame = computed(
  () => games.value.find((g) => g.id === form.value.gameId) || null,
);

const resolvedDeployType = computed(() => {
  const types = selectedGame.value?.supportedDeployTypes;
  if (!types || !types.length) return null;
  return ADOPTABLE_ORDER.find((t) => types.includes(t)) || null;
});

const canSubmit = computed(
  () =>
    Boolean(form.value.instanceName.trim()) &&
    Boolean(form.value.gameId) &&
    !loadingDeployConfig.value &&
    (resolvedDeployType.value !== "docker-compose" ||
      (Boolean(form.value.projectName.trim()) &&
        Boolean(form.value.workDir.trim()))),
);

function setDeployVariablesValues(values) {
  deployVariablesValues.value = { ...(values || {}) };
}

function resetDeployVariables() {
  deployVariables.value = [];
  setDeployVariablesValues({});
}

function normalizeDeployVariableValue(value, type) {
  if (type !== "integer") return value;
  const parsed = Number(value);
  return Number.isFinite(parsed) ? parsed : 0;
}

function prefillVariablesFromContainerEnv(variables) {
  const defaults = { ...deployVariablesValues.value };
  const env = {};
  for (const item of containerDetail.value?.env || []) {
    if (typeof item !== "string") continue;
    const separator = item.indexOf("=");
    if (separator > 0) {
      env[item.slice(0, separator)] = item.slice(separator + 1);
    }
  }
  const databasePortVariable = form.value.databaseConfig?.portVar;
  const databasePort = findDatabaseHostPort(
    databasePortVariable,
    form.value.defaultGamePort,
  );
  const actualValues = {};
  if (databasePort !== null) {
    actualValues[databasePortVariable] = databasePort;
  }
  variables.forEach((variable) => {
    const actual = env[variable.name];
    if (actual !== undefined && actual !== "") {
      actualValues[variable.name] = normalizeDeployVariableValue(
        actual,
        variable.type,
      );
    }
  });
  setDeployVariablesValues({ ...defaults, ...actualValues });
}

function findDatabaseHostPort(variableName, gamePort) {
  if (!variableName) return null;
  const declaredContainerPort =
    form.value.databaseConfig?.containerPort ?? 4000;
  const mappings = (containerDetail.value?.ports || []).filter(
    (port) =>
      Number(port.containerPort) === Number(declaredContainerPort) &&
      Number(port.containerPort) !== Number(gamePort) &&
      Number(port.hostPort) > 0,
  );
  if (mappings.length === 0) return null;
  const hostPorts = new Set(mappings.map((port) => Number(port.hostPort)));
  return hostPorts.size === 1 ? [...hostPorts][0] : null;
}

async function loadDeployConfig() {
  const requestId = ++deployConfigRequestId;
  const gameId = form.value.gameId;
  const deployType = resolvedDeployType.value;
  resetDeployVariables();
  if (!gameId || !deployType) {
    loadingDeployConfig.value = false;
    return;
  }

  loadingDeployConfig.value = true;
  try {
    const data = await getDeployConfig(gameId, deployType);
    if (
      requestId !== deployConfigRequestId ||
      form.value.gameId !== gameId ||
      resolvedDeployType.value !== deployType
    ) {
      return;
    }
    const variables = data.variables || [];
    form.value.databaseConfig = data.config?.database || null;
    form.value.defaultGamePort =
      selectedGame.value?.deployConfig?.defaultPorts?.game ??
      selectedGame.value?.defaultPort ??
      null;
    if (variables.length === 0) {
      resetDeployVariables();
    }
    const values = {};
    variables.forEach((variable) => {
      if (
        variable.defaultValue !== undefined &&
        variable.defaultValue !== null
      ) {
        values[variable.name] = normalizeDeployVariableValue(
          variable.defaultValue,
          variable.type,
        );
      }
    });
    setDeployVariablesValues(values);
    prefillVariablesFromContainerEnv(variables);
    // DeployVariableForm 在变量列表变化时会补齐默认值；先结束加载态，
    // 让组件以已合并的值挂载，避免容器实际值被默认值覆盖。
    loadingDeployConfig.value = false;
    deployVariables.value = variables;
  } catch (error) {
    if (requestId !== deployConfigRequestId) return;
    ElMessage.error("加载实例配置失败: " + (error.message || "未知错误"));
    resetDeployVariables();
  } finally {
    if (requestId === deployConfigRequestId) {
      loadingDeployConfig.value = false;
    }
  }
}

async function onOpen() {
  deployConfigRequestId++;
  resetDeployVariables();
  form.value = {
    instanceName: props.container?.containerName || "",
    gameId: null,
    projectName: "",
    workDir: "",
    serviceName: "",
    remark: "",
    databaseConfig: null,
    defaultGamePort: null,
  };
  guessed.value = false;
  containerDetail.value = null;
  loading.value = true;
  try {
    const [gameData, detail] = await Promise.all([
      getGameList({ status: 1 }),
      props.hostId && props.container?.containerId
        ? getContainerDetail(props.hostId, props.container.containerId)
        : Promise.resolve(null),
    ]);
    games.value = Array.isArray(gameData) ? gameData : gameData?.records || [];
    containerDetail.value = detail;

    // 按镜像名猜测游戏预选（猜不准可改）
    const imageName = (
      props.container?.imageName ||
      detail?.imageName ||
      ""
    ).toLowerCase();
    const hit = games.value.find(
      (g) => g.gameCode && imageName.includes(g.gameCode.toLowerCase()),
    );
    if (hit) {
      form.value.gameId = hit.id;
      guessed.value = true;
    }

    // compose labels 预填
    const labels = detail?.labels || {};
    form.value.projectName = labels["com.docker.compose.project"] || "";
    form.value.workDir = labels["com.docker.compose.project.working_dir"] || "";
    form.value.serviceName = labels["com.docker.compose.service"] || "";
    await loadDeployConfig();
  } catch (error) {
    ElMessage.error("加载认领信息失败: " + (error.message || "未知错误"));
  } finally {
    loading.value = false;
  }
}

async function onSubmit() {
  if (!props.hostId || !props.container?.containerId) return;
  if (loadingDeployConfig.value) {
    ElMessage.warning("实例配置加载中，请稍候");
    return;
  }
  if (variableFormRef.value) {
    const validation = variableFormRef.value.validate();
    if (!validation.valid) {
      ElMessage.warning(validation.message);
      return;
    }
  }
  submitting.value = true;
  try {
    const payload = {
      instanceName: form.value.instanceName.trim(),
      gameId: form.value.gameId,
      deployType: resolvedDeployType.value || undefined,
      configInfo: { ...deployVariablesValues.value },
      remark: form.value.remark || undefined,
    };
    if (resolvedDeployType.value === "docker-compose") {
      payload.projectName = form.value.projectName.trim();
      payload.workDir = form.value.workDir.trim();
      payload.serviceName = form.value.serviceName.trim() || undefined;
    }
    const instanceId = await adoptContainer(
      props.hostId,
      props.container.containerId,
      payload,
    );
    ElMessage.success(`认领成功，已创建实例 #${instanceId}`);
    visible.value = false;
    emit("adopted", { instanceId, container: props.container });
  } catch (error) {
    ElMessage.error("认领失败: " + (error.message || "未知错误"));
  } finally {
    submitting.value = false;
  }
}

// 用户主动换选游戏后清除猜测提示并重新加载该游戏的部署变量
async function onGameChange() {
  guessed.value = false;
  await loadDeployConfig();
}
</script>

<style scoped>
.guess-tip {
  font-size: 12px;
  color: var(--el-color-primary);
  margin-top: 4px;
}

.field-tip {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
</style>
