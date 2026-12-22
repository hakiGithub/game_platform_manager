import request from '@/utils/request'

/**
 * 云盘账号模块 API（ADR-0024）
 * 模块路径: /api/cloud
 */

/** 账号列表（不回显凭证） */
export function listCloudAccounts() {
  return request({ url: '/cloud/accounts', method: 'get' })
}

/**
 * 新增账号（添加即探活）
 * @param {Object} data - { name, providerType, settingsJson, displayName?, remark? }
 */
export function createCloudAccount(data) {
  return request({ url: '/cloud/accounts', method: 'post', data })
}

/** 重贴凭证 */
export function replaceCloudCredential(name, settingsJson) {
  return request({ url: `/cloud/accounts/${name}/credential`, method: 'put', data: { settingsJson } })
}

/** 更新展示信息 */
export function updateCloudAccount(name, data) {
  return request({ url: `/cloud/accounts/${name}`, method: 'put', data })
}

/** 删除账号 */
export function deleteCloudAccount(name) {
  return request({ url: `/cloud/accounts/${name}`, method: 'delete' })
}

/** 探活账号 */
export function verifyCloudAccount(name) {
  return request({ url: `/cloud/accounts/${name}/verify`, method: 'post' })
}

/** 查询配额 */
export function getCloudQuota(name) {
  return request({ url: `/cloud/accounts/${name}/quota`, method: 'get' })
}

/** 可用 Provider 及凭证表单元数据（动态表单用） */
export function listCloudProviders() {
  return request({ url: '/cloud/providers', method: 'get' })
}

/** 浏览账号目录（起始目录下拉用；value 已按 provider 语义解析） */
export function listAccountFolders(name, path = '/') {
  return request({ url: `/cloud/accounts/${name}/folders`, method: 'get', params: { path } })
}

/** 应用起始目录（更新 settings 并重建默认挂载） */
export function setAccountRootDir(name, value) {
  return request({ url: `/cloud/accounts/${name}/root-dir`, method: 'post', data: { value } })
}

// ===== OpenList 聚合实例（clp-sdk Aggregator / OpenListSync） =====

/** 聚合实例列表（不回显管理凭证） */
export function listCloudAggregators() {
  return request({ url: '/cloud/aggregators', method: 'get' })
}

/** 新增聚合实例（OpenList 管理地址与账号密码只进不出） */
export function createCloudAggregator(data) {
  return request({ url: '/cloud/aggregators', method: 'post', data })
}

/** 更新聚合连接（地址/管理账号密码） */
export function updateCloudAggregatorConnection(id, data) {
  return request({ url: `/cloud/aggregators/${id}/connection`, method: 'put', data })
}

/** 设置定时同步周期（5/6 字段 cron；空 = 关闭） */
export function updateCloudAggregatorSyncCron(id, syncCron) {
  return request({ url: `/cloud/aggregators/${id}/sync-cron`, method: 'put', data: { syncCron } })
}

/** 删除聚合实例（仍被 openlist 账号引用时后端拒绝） */
export function deleteCloudAggregator(id) {
  return request({ url: `/cloud/aggregators/${id}`, method: 'delete' })
}

/** 从 OpenList 同步存储为直连账号与挂载（dryRun 只预览） */
export function syncCloudAggregator(id, { dryRun = false, mountPrefix } = {}) {
  return request({
    url: `/cloud/aggregators/${id}/sync`,
    method: 'post',
    params: { dryRun, ...(mountPrefix ? { mountPrefix } : {}) },
  })
}

/** 可同步的 OpenList 驱动 → Provider 映射（UI 提示用） */
export function listCloudAggregatorDrivers() {
  return request({ url: '/cloud/aggregators/syncable-drivers', method: 'get' })
}
