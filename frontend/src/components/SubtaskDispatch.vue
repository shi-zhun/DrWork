<template>
  <section v-if="items.length" class="sd" :class="{ open }" aria-label="子任务分派">
    <button class="sd-head" type="button" :aria-expanded="open" @click="toggle">
      <svg class="sd-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <rect x="4.8" y="7.8" width="14.4" height="11" rx="3.2" />
        <path d="M12 3.6v4.2" />
        <circle cx="12" cy="3.1" r="1.1" />
        <path d="M9.4 12.4h.01M14.6 12.4h.01" stroke-width="2.2" />
        <path d="M9.6 15.5h4.8" />
        <path d="M4.8 10.8H3.5v3.6h1.3M19.2 10.8h1.3v3.6h-1.3" />
      </svg>
      <span class="sd-title">子任务</span>
      <span v-if="runningCount" class="sd-meta is-running">{{ runningCount }} 个运行中</span>
      <svg class="sd-chevron" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <path d="M6 9l6 6 6-6" />
      </svg>
    </button>
    <div class="sd-collapse" :class="{ open }">
      <div class="sd-clip" :inert="!open">
        <ul class="sd-list">
          <li v-for="(it, i) in items" :key="it.id || i">
            <component
              :is="it.runId ? 'button' : 'div'"
              class="sd-row"
              :type="it.runId ? 'button' : undefined"
              :title="it.runId ? '查看子任务详情（只读）' : undefined"
              @click="it.runId && $emit('open', it.id)"
            >
              <svg class="sd-row-icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                <rect x="4.8" y="7.8" width="14.4" height="11" rx="3.2" />
                <path d="M12 3.6v4.2" />
                <circle cx="12" cy="3.1" r="1.1" />
                <path d="M9.4 12.4h.01M14.6 12.4h.01" stroke-width="2.2" />
                <path d="M9.6 15.5h4.8" />
                <path d="M4.8 10.8H3.5v3.6h1.3M19.2 10.8h1.3v3.6h-1.3" />
              </svg>
              <span class="sd-row-name">{{ it.description || '子任务' }}</span>
              <span class="sd-row-state" :class="'is-' + (it.status || 'done')">{{ stateLabel(it.status) }}</span>
            </component>
          </li>
        </ul>
      </div>
    </div>
  </section>
</template>

<script setup>
/**
 * 回答消息里的「子任务」分派块（参考 WorkBuddy 的「协作分派」）。
 *
 * <p>为什么不能只放在 ThinkingTrace 里：思考流在回答完成后默认收起，
 * 收起后子任务明细就看不见了；这里把子任务列表独立成消息内可折叠区块，
 * 默认展开，完成/失败后仍留在对话里；点击已持久化的子任务打开只读详情。
 */
import { computed, ref } from 'vue'

const props = defineProps({
  /** [{ id, description, status, runId }]；runId 非空时可点击打开只读详情 */
  items: { type: Array, default: () => [] }
})
defineEmits(['open'])

const open = ref(true)
function toggle() { open.value = !open.value }

const runningCount = computed(() => props.items.filter((it) => it && it.status === 'running').length)

function stateLabel(status) {
  if (status === 'running') return '运行中'
  if (status === 'failed') return '失败'
  if (status === 'cancelled') return '已取消'
  return '已完成'
}
</script>

<style scoped>
.sd { margin: 4px 0 10px; }
.sd-head {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 2px;
  background: transparent;
  border: none;
  border-radius: 6px;
  cursor: pointer;
  font-size: var(--dcdr-fs-sm);
  color: var(--dcdr-text-3);
}
.sd-head:hover { color: var(--dcdr-text-1); }
.sd-head:focus-visible { outline: 2px solid var(--dcdr-accent-line); outline-offset: 2px; }
.sd-icon { width: 14px; height: 14px; flex: none; }
.sd-title { font-weight: var(--dcdr-fw-medium); }
.sd-meta { font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); }
.sd-meta.is-running { color: var(--dcdr-accent); }
.sd-chevron { width: 12px; height: 12px; flex: none; transition: transform 0.2s var(--dcdr-ease); transform: rotate(-90deg); }
.sd.open .sd-chevron { transform: rotate(0deg); }

.sd-collapse { display: grid; grid-template-rows: 0fr; transition: grid-template-rows 0.22s var(--dcdr-ease); }
.sd-collapse.open { grid-template-rows: 1fr; }
.sd-clip { min-height: 0; overflow: hidden; }
@media (prefers-reduced-motion: reduce) {
  .sd-collapse, .sd-chevron { transition: none; }
}

.sd-list { list-style: none; margin: 2px 0 0; padding: 0 0 0 2px; display: flex; flex-direction: column; gap: 1px; }
.sd-row {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  padding: 5px 6px;
  background: transparent;
  border: none;
  border-radius: 6px;
  color: var(--dcdr-text-2);
  font-size: var(--dcdr-fs-sm);
  line-height: 1.45;
  text-align: left;
}
button.sd-row { cursor: pointer; }
button.sd-row:hover { background: var(--dcdr-surface-faint); color: var(--dcdr-text-1); }
button.sd-row:focus-visible { outline: 2px solid var(--dcdr-accent-line); outline-offset: 1px; }
.sd-row-icon { width: 14px; height: 14px; flex: none; color: var(--dcdr-text-3); }
.sd-row-name { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: var(--dcdr-text-2); }
.sd-row-state { flex: none; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); }
.sd-row-state.is-running { color: var(--dcdr-accent); }
.sd-row-state.is-failed { color: var(--dcdr-danger); }
</style>
