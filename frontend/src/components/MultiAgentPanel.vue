<template>
  <div v-if="items.length" class="map">
    <div class="map-head">
      <span class="map-title">子任务</span>
      <span v-if="runningCount" class="map-running">
        <i class="map-dot" aria-hidden="true" />
        {{ runningCount }} 个运行中
      </span>
      <span class="map-total">{{ total }} 个</span>
    </div>
    <div class="map-scroll">
      <BranchedMenu
        :items="items"
        :active="active"
        :default-open="[0]"
        aria-label="子任务面板"
        @select="(value, item) => $emit('select', value, item)"
      />
    </div>
  </div>
</template>

<script setup>
/**
 * 输入框上方的子任务面板（V4.1 delta）。
 * <p>子任务不再出现在思考流里：按用户轮次分组的 BranchedMenu 常驻在输入框上面，
 * 运行中/完成/失败状态和短标题一眼可见；点击已完成子任务跳转到只读的子任务详情。
 */
import { computed } from 'vue'
import BranchedMenu from '@/components/BranchedMenu.vue'

const props = defineProps({
  /** BranchedMenu sections: [{key, label, children:[{value,label,status,icon,live,disabled}]}] */
  items: { type: Array, default: () => [] },
  active: { type: String, default: '' }
})
defineEmits(['select'])

const allLeaves = computed(() => props.items.flatMap((it) => (Array.isArray(it.children) ? it.children : [])))
const total = computed(() => allLeaves.value.length)
const runningCount = computed(() => allLeaves.value.filter((k) => k.status === 'running').length)
</script>

<style scoped>
.map {
  margin: 0 0 8px;
  padding: 8px 10px 6px;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-inner, 10px);
  background: var(--dcdr-surface-faint);
}
.map-head {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 0 2px 4px;
  font-size: var(--dcdr-fs-xs);
  color: var(--dcdr-text-2);
}
.map-title { font-weight: var(--dcdr-fw-semibold); color: var(--dcdr-text-1); }
.map-running {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  color: var(--dcdr-accent);
  font-size: var(--dcdr-fs-2xs);
}
.map-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: currentColor;
  animation: mapPulse 1.2s ease-in-out infinite;
}
.map-total { margin-left: auto; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
.map-scroll { max-height: 220px; overflow-y: auto; }
@keyframes mapPulse { 0%, 100% { opacity: 0.4; } 50% { opacity: 1; } }
@media (prefers-reduced-motion: reduce) {
  .map-dot { animation: none; }
}
</style>
