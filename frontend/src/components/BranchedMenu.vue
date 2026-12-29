<template>
  <nav ref="navEl" class="bm" :style="navStyle" :aria-label="ariaLabel">
    <span class="bm-marker" :data-on="markerOn ? '' : undefined" :style="markerStyle" aria-hidden="true" />
    <div v-for="(section, i) in items" :key="section.key ?? i" class="bm-sec" :data-open="isOpen(i) ? '' : undefined">
      <button
        :ref="(el) => setHeadEl(i, el)"
        type="button"
        class="bm-head"
        :aria-expanded="section.children ? isOpen(i) : undefined"
        :aria-current="!section.children && leafValue(section) === active ? 'true' : undefined"
        :data-active="!section.children && leafValue(section) === active ? '' : undefined"
        @click="onHead(section, i)"
      >
        <span class="bm-head-label">{{ section.label }}</span>
        <svg v-if="section.children" class="bm-chev" viewBox="0 0 24 24" aria-hidden="true">
          <path d="M6 9l6 6 6-6" />
        </svg>
      </button>
      <div v-if="section.children" class="bm-body" :aria-hidden="!isOpen(i)">
        <div class="bm-fold">
          <div class="bm-tree" :style="{ height: bodyHeight(section.children.length) + 'px' }">
            <svg class="bm-lines" :width="indent" :height="bodyHeight(section.children.length)" aria-hidden="true">
              <path class="bm-base" :d="trunkPath(section.children.length)" />
              <path v-for="(kid, k) in section.children" :key="'b' + kidKey(kid, k)" class="bm-base" :d="branchPath(k)" />
              <path
                v-for="(kid, k) in section.children"
                :key="'r' + kidKey(kid, k)"
                class="bm-reach"
                :class="{ on: kid.value === active }"
                :d="reachPath(k)"
                :style="reachStyle(kid, k)"
              />
            </svg>
            <button
              v-for="(kid, k) in section.children"
              :key="kidKey(kid, k)"
              type="button"
              class="bm-item"
              :class="['is-' + (kid.icon || kid.status || 'done'), { disabled: kid.disabled }]"
              :disabled="kid.disabled"
              :data-active="kid.value === active ? '' : undefined"
              :aria-current="kid.value === active ? 'true' : undefined"
              :tabindex="isOpen(i) && !kid.disabled ? 0 : -1"
              :title="kid.label"
              @click="select(kid)"
            >
              <span class="bm-icon" aria-hidden="true">
                <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
                  <path v-for="(d, p) in iconPaths(kid)" :key="p" :d="d" />
                </svg>
              </span>
              <span class="bm-item-label">{{ kid.label }}</span>
            </button>
          </div>
        </div>
      </div>
    </div>
  </nav>
</template>

<script setup>
/**
 * 树形分支菜单（Vue 3 适配版，参考 reactbits BranchedMenu 的几何与动效）。
 * <p>只用本项目 --dcdr-* 令牌与内联 SVG 图标，不引入 React / Hugeicons 依赖。
 * 样式见 styles/branched-menu.css（全局 .bm-* 前缀）。
 */
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'

const props = defineProps({
  items: { type: Array, default: () => [] },
  active: { type: String, default: '' },
  defaultOpen: { type: [Number, Array], default: 0 },
  ariaLabel: { type: String, default: '子任务列表' },
  rowHeight: { type: Number, default: 34 },
  indent: { type: Number, default: 38 },
  trunk: { type: Number, default: 14 },
  radius: { type: Number, default: 10 },
  lineWidth: { type: Number, default: 1.5 },
  fontSize: { type: Number, default: 13 }
})
const emit = defineEmits(['select', 'toggle'])

const PAD = 6
const MARK = 16
const ICONS = {
  done: ['M5 12.6l4.2 4.2L19 7.4'],
  fail: ['M7 7l10 10', 'M17 7L7 17'],
  cancel: ['M6 6l12 12'],
  run: ['M12 3.5a8.5 8.5 0 108.5 8.5'],
  task: ['M12 3.8l7.6 3.9L12 11.6 4.4 7.7 12 3.8Z', 'M4.4 12l7.6 3.9 7.6-3.9', 'M4.4 16.3l7.6 3.9 7.6-3.9']
}

const navEl = ref(null)
const headEls = reactive({})
const markerTop = ref(-1)
const initial = Array.isArray(props.defaultOpen)
  ? props.defaultOpen
  : (props.defaultOpen >= 0 ? [props.defaultOpen] : [])
const open = ref(new Set(initial))
let ro = null

const activeSection = computed(() =>
  props.items.findIndex((it) => Array.isArray(it.children) && it.children.some((k) => k.value === props.active))
)
const markerOn = computed(() => activeSection.value >= 0 && open.value.has(activeSection.value))
const markerStyle = computed(() => ({
  transform: `translateY(${Math.max(markerTop.value, 0)}px)`,
  opacity: markerOn.value && markerTop.value >= 0 ? 1 : 0
}))
const navStyle = computed(() => ({
  '--bm-row': `${props.rowHeight}px`,
  '--bm-indent': `${props.indent}px`,
  '--bm-trunk': `${props.trunk}px`,
  '--bm-font': `${props.fontSize}px`,
  '--bm-line-w': props.lineWidth
}))

function setHeadEl(i, el) {
  if (el) headEls[i] = el
  else delete headEls[i]
}
function isOpen(i) { return open.value.has(i) }
function leafValue(section) { return section.value ?? section.label }
function kidKey(kid, k) { return kid?.value ?? kid?.label ?? k }
function iconPaths(kid) { return ICONS[kid.icon] || ICONS[kid.status] || ICONS.task }
function select(kid) {
  if (!kid || kid.disabled) return
  emit('select', kid.value, kid)
}
function onHead(section, i) {
  if (!Array.isArray(section.children)) {
    if (!section.disabled) emit('select', leafValue(section), section)
    return
  }
  const next = new Set(open.value)
  const on = !next.has(i)
  if (on) next.add(i)
  else next.delete(i)
  open.value = next
  emit('toggle', i, on)
  nextTick(placeMarker)
}

// 几何与 React 版一致：树干竖线 + 每个子项一条圆角分支
const bodyHeight = (count) => PAD * 2 + count * props.rowHeight
const rowY = (k) => PAD + k * props.rowHeight + props.rowHeight / 2
const curveRadius = computed(() => Math.max(0, Math.min(props.radius, props.rowHeight / 2 - 2, props.indent - props.trunk - 8)))
const endX = computed(() => Math.max(props.trunk, props.indent - 8))
const trunkPath = (count) => `M ${props.trunk} 0 V ${Math.max(0, rowY(Math.max(0, count - 1)) - curveRadius.value)}`
function branchPath(k) {
  const r = curveRadius.value
  const y = rowY(k)
  return `M ${props.trunk} ${y - r} A ${r} ${r} 0 0 0 ${props.trunk + r} ${y} H ${endX.value}`
}
function reachPath(k) {
  const r = curveRadius.value
  const y = rowY(k)
  return `M ${props.trunk} 0 V ${y - r} A ${r} ${r} 0 0 0 ${props.trunk + r} ${y} H ${endX.value}`
}
const reachLength = (k) => rowY(k) - curveRadius.value + (Math.PI * curveRadius.value) / 2 + (endX.value - props.trunk - curveRadius.value)
function reachStyle(kid, k) {
  const len = reachLength(k)
  return { strokeDasharray: len, strokeDashoffset: kid.value === props.active ? 0 : len }
}

function placeMarker() {
  if (activeSection.value < 0) { markerTop.value = -1; return }
  const el = headEls[activeSection.value]
  if (!el) { markerTop.value = -1; return }
  markerTop.value = el.offsetTop + (el.offsetHeight - MARK) / 2
}

watch([activeSection, markerOn, () => props.items.length, () => props.active, () => props.rowHeight], () => nextTick(placeMarker), { flush: 'post' })

onMounted(() => {
  nextTick(placeMarker)
  if (typeof ResizeObserver !== 'undefined') {
    ro = new ResizeObserver(() => placeMarker())
    if (navEl.value) ro.observe(navEl.value)
  }
})
onBeforeUnmount(() => { if (ro) ro.disconnect() })
</script>
