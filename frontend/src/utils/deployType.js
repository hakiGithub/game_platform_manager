/**
 * 部署方式（deploy type）的唯一前端所有者。
 *
 * <p>部署方式是一个**闭集**：后端 `DeployAdapter.DeployType` 枚举有 4 个值。
 * 但它的能力（是否 docker 类、是否可被认领）和展示名，改造前被四个视图各自重述，
 * 已经漂成三种用户可见的名字：
 *
 * <table>
 *   <caption>改造前的三份显示名</caption>
 *   <tr><th>位置</th><th>linuxgsm-docker 的显示名</th></tr>
 *   <tr><td>views/instance/detail.vue</td><td>LinuxGSM Docker 部署</td></tr>
 *   <tr><td>views/game/index.vue</td><td>LinuxGSM Docker</td></tr>
 *   <tr><td>views/instance/detail.vue（header 简写）</td><td>LGSM Docker</td></tr>
 * </table>
 *
 * <p>还暴露出一处真实不一致：`game/index.vue` 知道 5 种（含 `native`），
 * 而 `detail.vue` 的表只有 4 种，缺 `native` 时回退成 "-"。
 *
 * <h3>关于 native 的裁决</h3>
 * <p>{@code native} **不是**独立部署方式。它是游戏元数据里的历史别名，
 * 后端 `DeploymentAccess.classify()` 会把 {@code null}/空/{@code "native"}
 * 一律归一为 {@code linuxgsm}。因此本表不为它单列一项；
 * {@link normalise} 会在入口处把它折叠成 {@code linuxgsm}，
 * 既让旧数据仍能正确显示，又不制造第五种类型。
 *
 * <p>先例：{@code utils/instanceStatus.js}（ADR-0005 的状态词汇表前端映射）。
 * 语义来源：ADR-0010 决策 6（docker 类部署）、ADR-0023（容器认领）。
 */

/** 部署方式代码（与后端 DeployType.code 逐字一致，这是唯一出现它们的地方）。 */
export const DEPLOY_TYPE = {
  LINUX_GSM: "linuxgsm",
  DOCKER: "docker",
  DOCKER_COMPOSE: "docker-compose",
  LINUX_GSM_DOCKER: "linuxgsm-docker",
};

/**
 * 一张表，能力作为列。改动部署方式「怎么显示/能不能认领」只需改这里。
 *
 * - `label`    完整显示名（详情页、下拉、表格统一用这一个）
 * - `short`    空间紧张处的简写（不影响语义）
 * - `tag`      el-tag 颜色类型
 * - `adoptable` 能否被「容器认领」创建为实例（ADR-0023）
 */
const DEPLOY_TYPES = [
  {
    type: DEPLOY_TYPE.DOCKER,
    label: "Docker",
    short: "Docker",
    tag: "primary",
    adoptable: true,
  },
  {
    type: DEPLOY_TYPE.DOCKER_COMPOSE,
    label: "Docker Compose",
    short: "Compose",
    tag: "success",
    adoptable: true,
  },
  {
    type: DEPLOY_TYPE.LINUX_GSM_DOCKER,
    label: "LinuxGSM Docker",
    short: "LGSM Docker",
    tag: "danger",
    adoptable: true,
  },
  {
    type: DEPLOY_TYPE.LINUX_GSM,
    label: "LinuxGSM",
    short: "LinuxGSM",
    tag: "warning",
    adoptable: false,
  },
];

/**
 * 归一部署方式：把历史别名折叠到闭集内的规范值。
 *
 * <p>`null` / 空 / `"native"` → `linuxgsm`（后端同样处理）。
 *
 * @param {string} deployType 原始值
 * @returns {string|undefined} 规范值；无法识别时原样返回
 */
export function normalise(deployType) {
  if (!deployType) return DEPLOY_TYPE.LINUX_GSM;
  if (deployType === "native") return DEPLOY_TYPE.LINUX_GSM;
  return deployType;
}

/** 全部部署方式（供下拉/遍历；返回副本，调用方无法改坏内部表）。 */
export function allDeployTypes() {
  return DEPLOY_TYPES.map((entry) => ({ ...entry }));
}

/**
 * 某一项的能力行；未知类型返回 undefined。
 *
 * <p>注意与 {@link normalise} 的分工：`normalise` 服务于**分类**（null/native 都算
 * linuxgsm，因为后端就是这么归一的）；而 `entryOf` 服务于**展示**，
 * 空值应当显示 "-" 而不是被说成 "LinuxGSM"。因此这里先短路空值。
 */
export function entryOf(deployType) {
  if (!deployType) return undefined;
  const key = normalise(deployType);
  return DEPLOY_TYPES.find((entry) => entry.type === key);
}

/**
 * 是否 Docker 类部署（ADR-0010 决策 6）。
 *
 * <p>决定「控制台走 docker exec 还是宿主机 shell」「文件路由走容器还是宿主机」
 * 这条承重判断，因此必须与后端 `DeploymentAccess.isDockerDeploy` 保持同义。
 */
export function isDockerLike(deployType) {
  const key = normalise(deployType);
  return (
    key === DEPLOY_TYPE.DOCKER ||
    key === DEPLOY_TYPE.DOCKER_COMPOSE ||
    key === DEPLOY_TYPE.LINUX_GSM_DOCKER
  );
}

/** 能否被容器认领（ADR-0023）。 */
export function isAdoptable(deployType) {
  const entry = entryOf(deployType);
  return entry ? entry.adoptable : false;
}

/** 完整显示名；未识别时回退为原始值或 "-"。 */
export function labelOf(deployType) {
  const entry = entryOf(deployType);
  if (entry) return entry.label;
  return deployType || "-";
}

/** 简写显示名。 */
export function shortOf(deployType) {
  const entry = entryOf(deployType);
  if (entry) return entry.short;
  return deployType || "-";
}

/** el-tag 颜色类型；未识别回退 info。 */
export function tagOf(deployType) {
  const entry = entryOf(deployType);
  return entry ? entry.tag : "info";
}
