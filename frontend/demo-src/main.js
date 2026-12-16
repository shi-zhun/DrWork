import { createApp } from 'vue'
import App from './App.vue'
import './styles.css'
import { initUiFx } from '../src/interactions/uiFx.js'

// 直接挂到 body：demo 不需要额外的容器 div，也不会与主站的 #app 冲突。
createApp(App).mount(document.body)

// 全站交互层（聚光灯/磁吸/光晕/涟漪/页签滑块，见 src/interactions/uiFx.js）：
// 必须在 mount 之后挂——demo 以 document.body 为挂载点，Vue 会替换 body 子内容，
// 挂早了 uiFx 追加到 body 的光晕/标签节点会被清掉（主站挂载点是 #app 子 div，无此问题）。
initUiFx()
