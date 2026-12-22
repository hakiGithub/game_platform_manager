import { computed, ref, watch } from 'vue'

/**
 * 主题 / 密度 / 边角 的运行时状态。
 *
 * 契约见 docs/design/ui-theme-contract.md，决策见 ADR-0037。
 * - 主题预设：dark（Night Operations）/ light（Daylight）/ contrast（Graphite）
 * - 密度旋钮：comfortable / compact
 * - 边角旋钮：rounded / crisp
 *
 * 只写 <html data-*>，具体取值由 src/styles/tokens.css 消费。
 * 禁止在此拼装色值 —— 色值只能存在于 tokens.css。
 */

const STORAGE_KEY = 'gpm.ui-prefs'

export const THEMES = [
  { value: 'dark', label: 'Night Operations', hint: '深色运维，默认' },
  { value: 'light', label: 'Daylight', hint: '浅色高可读' },
  { value: 'contrast', label: 'Graphite', hint: '近纯黑 + 等宽字体' }
]
export const DENSITIES = [
  { value: 'comfortable', label: '舒适', hint: '默认间距' },
  { value: 'compact', label: '紧凑', hint: '压缩留白' }
]
export const RADII = [
  { value: 'rounded', label: '圆润', hint: '默认圆角' },
  { value: 'crisp', label: '利落', hint: '直角' }
]

const VALID = {
  theme: THEMES.map((t) => t.value),
  density: DENSITIES.map((d) => d.value),
  radius: RADII.map((r) => r.value)
}

export const DEFAULT_PREFS = { theme: 'dark', density: 'comfortable', radius: 'rounded' }

/** 读取持久化偏好；任何非法值都回落到默认，避免坏值把界面搞成无色。 */
export function readPrefs() {
  try {
    const raw = localStorage.getItem(STORAGE_KEY)
    if (!raw) return { ...DEFAULT_PREFS }
    const parsed = JSON.parse(raw)
    return {
      theme: VALID.theme.includes(parsed?.theme) ? parsed.theme : DEFAULT_PREFS.theme,
      density: VALID.density.includes(parsed?.density) ? parsed.density : DEFAULT_PREFS.density,
      radius: VALID.radius.includes(parsed?.radius) ? parsed.radius : DEFAULT_PREFS.radius
    }
  } catch {
    return { ...DEFAULT_PREFS }
  }
}

/** 把偏好写到 <html data-*> 上。 */
export function applyPrefs(prefs) {
  const root = document.documentElement
  root.setAttribute('data-theme', prefs.theme)
  root.setAttribute('data-density', prefs.density)
  root.setAttribute('data-radius', prefs.radius)
  // Element Plus 官方暗色机制：dark/contrast 走 html.dark
  root.classList.toggle('dark', prefs.theme !== 'light')
}

/** 全局响应式偏好（单例）。 */
const prefs = ref(readPrefs())
let initialized = false

export function useTheme() {
  if (!initialized) {
    initialized = true
    applyPrefs(prefs.value)
    watch(
      prefs,
      (next) => {
        applyPrefs(next)
        try {
          localStorage.setItem(STORAGE_KEY, JSON.stringify(next))
        } catch {
          /* 隐私模式下写入失败，不影响本次会话 */
        }
      },
      { deep: true }
    )
  }

  return {
    prefs,
    theme: computed(() => prefs.value.theme),
    density: computed(() => prefs.value.density),
    radius: computed(() => prefs.value.radius),
    themes: THEMES,
    densities: DENSITIES,
    radii: RADII,
    setTheme: (v) => { if (VALID.theme.includes(v)) prefs.value.theme = v },
    setDensity: (v) => { if (VALID.density.includes(v)) prefs.value.density = v },
    setRadius: (v) => { if (VALID.radius.includes(v)) prefs.value.radius = v },
    /** 在 dark / light 之间来回切（Header 的快捷按钮用）。 */
    toggleLightDark: () => {
      prefs.value.theme = prefs.value.theme === 'dark' ? 'light' : 'dark'
    },
    reset: () => { prefs.value = { ...DEFAULT_PREFS } }
  }
}

/** 在 app.mount 之前调用一次，避免首帧闪回默认主题。 */
export function initTheme() {
  applyPrefs(prefs.value)
  try {
    document.documentElement.classList.add('theme-ready')
  } catch {
    /* ignore */
  }
}
