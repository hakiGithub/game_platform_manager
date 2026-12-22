import { createApp } from 'vue'
import { createPinia } from 'pinia'
import ElementPlus from 'element-plus'
import zhCn from 'element-plus/dist/locale/zh-cn.mjs'
import * as ElementPlusIconsVue from '@element-plus/icons-vue'
import WujieVue from 'wujie-vue3'

import App from './App.vue'
import router from './router'

import 'element-plus/dist/index.css'
import 'element-plus/theme-chalk/dark/css-vars.css'
import 'nprogress/nprogress.css'
// 主题 token 层：唯一事实源，只 import 一次（ADR-0037）。
// 必须在 index.scss 之前，让后者复用这些变量。
import '@/styles/tokens.css'
import '@/styles/index.scss'

// 初始化主题/密度/边角：从 localStorage 读取并写到 <html data-*>。
// 与 index.html 的内联防闪脚本配合使用（脚本先设属性，这里做兜底与订阅）。
import { initTheme } from '@/composables/useTheme'
initTheme()

const app = createApp(App)

// 注册所有 Element Plus 图标
for (const [key, component] of Object.entries(ElementPlusIconsVue)) {
  app.component(key, component)
}

app.use(createPinia())
app.use(router)
app.use(ElementPlus, { locale: zhCn })
// 注册无界微前端插件
app.use(WujieVue)

app.mount('#app')
