import { createApp } from 'vue'
import { createPinia } from 'pinia'
// Element Plus 组件按需引入: 模板里的 el-* 组件 / v-loading 由 unplugin-vue-components
// (vite.config.js) 在编译期连样式一并改写成具名 import, 未用到的组件样式不进包。
// 这里只补两组自动解析覆盖不到的: 全局 base/暗色变量, 以及 JS 里手动 import 的
// ElMessage / ElMessageBox(及其依赖的 button/overlay)与 v-loading 的 Loading 样式。
// 本项目对 EP 的形状覆盖在 styles/element.css —— 选择器都带 :root 前缀提了特异性,
// 不再依赖"EP 样式先加载"的顺序, 异步 chunk 后插入的组件 CSS 也压不过它。
// (见 docs/04-测试与质量/04-前端优化清单.md 第 10 / R2 项)
import 'element-plus/theme-chalk/base.css'
// Element Plus 暗色变量：靠 <html class="dark"> 生效，具体色值在 theme.css 里被覆盖成我们的令牌
import 'element-plus/theme-chalk/dark/css-vars.css'
import 'element-plus/theme-chalk/el-button.css'
import 'element-plus/theme-chalk/el-overlay.css'
import 'element-plus/theme-chalk/el-loading.css'
import 'element-plus/theme-chalk/el-message.css'
import 'element-plus/theme-chalk/el-message-box.css'
// 图标不再全局注册: 项目里用到的图标(AdminView / AuthView / AppHeader)都已在各自文件里
// 局部 import, 全局注册那几百个图标只会白白进主包。新增图标请同样局部 import。
import App from './App.vue'
import '@/styles/index.css'
import { useThemeStore } from '@/stores/theme'
import { installErrorHandlers } from '@/utils/errorReporter'
import { initUiFx } from '@/interactions/uiFx'

const app = createApp(App)

// 全局错误兜底(第 21 项): Vue 渲染错误 / 未处理的 Promise 拒绝 / window 运行时错误
// 统一收敛到 utils/errorReporter, 必须在 mount 之前装。上报通道见该文件顶部说明。
installErrorHandlers(app)

const pinia = createPinia()
app.use(pinia)

// 主题要在挂载前初始化一次：index.html 的内联脚本已设好首屏，
// 这里补上"跟随系统"的监听，并保证 Pinia 内的状态与 DOM 一致
useThemeStore(pinia).init()

// 全站交互层（聚光灯/倾斜/磁吸/光标氛围/页签滑块）：三套主题共用，颜色走令牌，
// 见 interactions/uiFx.js
initUiFx()

app.mount('#app')
