<template>
  <div class="hub">
    <!-- 二级导航: 把同类页面收在同一个顶栏入口下。
         顶栏只留"用户此刻想干什么"(对话/创作/专家/自动化…), 具体到哪一页交给这里 -->
    <nav class="hub-nav" role="tablist" aria-label="二级导航">
      <!-- 滑块指示器：实际位置由 placeIndicator 按当前页签的 offset 写入，
           切换时靠 CSS 弹簧曲线滑过去；颜色仍走令牌，深/浅两档都适用
           （浅色下在 theme.css 里覆盖为白 pill） -->
      <span ref="indicatorRef" class="hub-tab-indicator" aria-hidden="true"></span>
      <button
        v-for="(t, i) in tabs"
        :key="t.key"
        :ref="(el) => setTabRef(el, i)"
        class="hub-tab"
        :class="{ active: tab === t.key }"
        role="tab"
        :aria-selected="tab === t.key"
        :tabindex="tab === t.key ? 0 : -1"
        :title="t.hint"
        @click="select(t.key)"
        @keydown.left.prevent="focusSibling(-1)"
        @keydown.right.prevent="focusSibling(1)"
      >{{ t.label }}</button>
    </nav>

    <div class="hub-body">
      <!-- 直接挂载原有视图, 不为容器改它们的布局:
           它们的根元素都是 flex:1(本就适配 app-main 这个 flex 行容器), 换个父级依然成立;
           一旦在这里另加一层尺寸约束, 各页面自己的滚动行为就会分别出问题 -->
      <slot />
    </div>
  </div>
</template>

<script setup>
/**
 * 二级页容器的外壳 —— 只负责"一排页签 + 一个填满剩余高度的内容区"。
 * <p>
 * 抽出来是因为它已经有三个使用者(专家 / 自动化 / 运维)。三份拷贝必然漂移:
 * 早晚会有一个容器忘了 min-height:0, 表现为"某一页滚动失效"这种只有肉眼能发现的问题。
 */
import { nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { confirmLeave } from '@/utils/unsavedGuard'

const props = defineProps({
  /** [{ key, label, hint }]; hint 作为 title 提示, 说明这一页是干什么的 */
  tabs: { type: Array, required: true },
  /** 当前二级页 key */
  tab: { type: String, required: true }
})
const emit = defineEmits(['update:tab'])

/**
 * 切页签会卸载当前二级页(v-else-if), 画布这类未保存的改动会直接丢: 先过一遍离开守卫。
 * 只有在守卫里登记了「有未保存改动」的页面才会弹确认, 其余页面这里等于直接放行。
 */
async function select(key) {
  if (key === props.tab) return
  if (!(await confirmLeave())) return
  emit('update:tab', key)
}

/* ---- 滑块指示器定位 ----
   页签是等高 pill、只在同一行内切换，所以指示器只需要 offsetLeft/Top + 宽高四件套。
   首帧放置关过渡直接就位（避免从左上角滑进来），之后切换才播弹簧曲线；
   页签守卫取消切换时 tab prop 不变，watch 不触发，指示器也不会乱动。 */
const indicatorRef = ref(null)
const tabRefs = ref([])
let indicatorPlaced = false
let navObserver = null

function setTabRef(el, index) {
  if (el) tabRefs.value[index] = el
}

function placeIndicator() {
  const indicator = indicatorRef.value
  if (!indicator) return
  const index = props.tabs.findIndex((t) => t.key === props.tab)
  const btn = tabRefs.value[index]
  if (!btn) return
  const { offsetLeft: x, offsetTop: y, offsetWidth: w, offsetHeight: h } = btn
  if (!indicatorPlaced) {
    indicatorPlaced = true
    indicator.style.transition = 'none'
    indicator.style.width = `${w}px`
    indicator.style.height = `${h}px`
    indicator.style.transform = `translate(${x}px, ${y}px)`
    indicator.style.opacity = '1'
    requestAnimationFrame(() => {
      indicator.style.transition = ''
    })
    return
  }
  indicator.style.width = `${w}px`
  indicator.style.height = `${h}px`
  indicator.style.transform = `translate(${x}px, ${y}px)`
}

watch(() => props.tab, () => nextTick(placeIndicator))

onMounted(() => {
  nextTick(placeIndicator)
  // 字体加载完成后字宽变化、窗口缩放都会让页签位置漂移：三条路径都补一次定位
  if (document.fonts?.ready) document.fonts.ready.then(() => placeIndicator()).catch(() => {})
  window.addEventListener('load', placeIndicator)
  const nav = indicatorRef.value?.parentElement
  if (nav && typeof ResizeObserver !== 'undefined') {
    navObserver = new ResizeObserver(() => placeIndicator())
    navObserver.observe(nav)
  }
})

onUnmounted(() => {
  window.removeEventListener('load', placeIndicator)
  navObserver?.disconnect()
})

/** 页签的左右箭头导航：焦点只落在当前页签上，方向键切换时同样过离开守卫 */
function focusSibling(step) {
  const nodes = Array.from(document.querySelectorAll('.hub-nav [role="tab"]'))
  const index = nodes.indexOf(document.activeElement)
  if (index < 0 || !nodes.length) return
  const next = (index + step + nodes.length) % nodes.length
  nodes[next].focus()
  select(props.tabs[next].key)
}
</script>

<style scoped>
.hub { flex: 1; display: flex; flex-direction: column; overflow: hidden; min-width: 0; }

.hub-nav {
  position: relative;
  flex: none;
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 7px 24px;
  /* 常驻页签条用实色底(同 AppHeader 的取舍, 清单 R4) */
  background: var(--dcdr-header-bg);
  border-bottom: 1px solid var(--dcdr-border);
}
/* 滑块指示器：尺寸/位置由 placeIndicator 写入内联样式，这里只定外观与弹簧曲线。
   曲线走全局令牌 --dcdr-ease-spring（520ms、带轻微过冲），
   宽度变化与位移同曲线同速，避免「先变宽再平移」的两段感。 */
.hub-tab-indicator {
  position: absolute;
  left: 0;
  top: 0;
  z-index: 0;
  border-radius: var(--dcdr-radius-pill);
  background: var(--dcdr-accent-wash);
  border: 1px solid var(--dcdr-accent-line);
  opacity: 0;
  pointer-events: none;
  transition:
    transform 520ms var(--dcdr-ease-spring),
    width 520ms var(--dcdr-ease-spring),
    height 520ms var(--dcdr-ease-spring),
    opacity 180ms ease;
}
@media (prefers-reduced-motion: reduce) {
  .hub-tab-indicator { transition: none; }
}
/* 字号与选中态都对齐 styles/element.css 的 .el-tabs__item:
   运维区顶上是这排二级页签、页内还有一层 el-tabs, 两处字形不同肉眼很明显。
   选中态只靠底色/文字色区分, 不再单独加粗, 否则切换时字宽会跳。 */
.hub-tab {
  position: relative;
  z-index: 1;
  padding: 6px 13px;
  font-size: var(--dcdr-fs-sm);
  color: var(--dcdr-text-3);
  background: transparent;
  border: 1px solid transparent;
  border-radius: var(--dcdr-radius-pill);
  cursor: pointer;
  user-select: none;
  transition: background 0.2s, color 0.2s, border-color 0.2s;
}
.hub-tab:hover { background: var(--dcdr-hover); color: var(--dcdr-text-1); }
.hub-tab.active:hover { background: transparent; }
.hub-tab.active {
  /* 底色与描边改由滑块指示器承担（切换时一起滑），自身只留文字色变化，
     否则会出现「新页签立刻变色、指示器随后赶到」的双段动画 */
  background: transparent;
  border-color: transparent;
  color: var(--dcdr-accent-soft);
}

/* 子页要在这里"填满并自己滚": overflow:hidden + min-height:0 缺一个, 长列表就会把外层撑开 */
.hub-body { flex: 1; display: flex; overflow: hidden; min-height: 0; min-width: 0; }

</style>
