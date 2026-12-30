<template>
  <div v-if="visible" ref="rootEl" class="mem">
    <button class="mem-chip" type="button" :aria-expanded="open" @click="open = !open">
      <svg viewBox="0 0 24 24" fill="none" aria-hidden="true">
        <path d="M9 4.8a3 3 0 00-3 3 2.6 2.6 0 00-1 5 2.8 2.8 0 003.8 3.6A2.6 2.6 0 0012 18V5.8a2 2 0 00-3-1Z" stroke="currentColor" stroke-width="1.6" stroke-linejoin="round" />
        <path d="M15 4.8a3 3 0 013 3 2.6 2.6 0 011 5 2.8 2.8 0 01-3.8 3.6A2.6 2.6 0 0112 18" stroke="currentColor" stroke-width="1.6" stroke-linejoin="round" />
      </svg>
      <span>本轮记忆</span>
      <b>{{ injectedCount }}</b>
      <span v-if="excludedCount" class="mem-excluded">已排除 {{ excludedCount }}</span>
      <svg class="mem-chevron" :class="{ 'is-open': open }" viewBox="0 0 24 24" fill="none" aria-hidden="true">
        <path d="M8 10l4 4 4-4" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" />
      </svg>
    </button>

    <div v-if="open" class="mem-panel">
      <p class="mem-lead">
        这是发送时预计会带进上下文的长期记忆。点「排除」只在当前会话内生效，不会改动记忆库。
        <span v-if="loading" class="mem-loading">刷新中…</span>
      </p>
      <ul class="mem-list">
        <li v-for="item in items" :key="item.id" class="mem-item" :class="{ 'is-excluded': item.excluded, 'is-budget': !item.injected && !item.excluded }">
          <span class="mem-state">
            {{ item.excluded ? '本轮排除' : (item.injected ? '将注入' : '超出预算') }}
          </span>
          <span class="mem-content">{{ item.content }}</span>
          <span class="mem-meta">
            <span v-if="item.topic">{{ item.topic }}</span>
            <span v-if="item.pinned">置顶</span>
            <span>{{ scopeLabel(item.scope) }}</span>
          </span>
          <button class="mem-toggle" type="button" :disabled="loading" @click="emit('toggle', item.id)">
            {{ item.excluded ? '恢复' : '排除' }}
          </button>
        </li>
      </ul>
      <p v-if="!items.length" class="mem-empty">当前没有可注入的长期记忆。</p>
    </div>
  </div>
</template>

<script setup>
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { getMemoryPreview } from '@/api/chat'

const props = defineProps({
  loggedIn: { type: Boolean, default: false },
  sessionId: { type: String, default: '' },
  agentId: { type: String, default: '' },
  query: { type: String, default: '' },
  excludedIds: { type: Array, default: () => [] }
})

const emit = defineEmits(['toggle'])

const open = ref(false)
const rootEl = ref(null)
const loading = ref(false)
const items = ref([])
const injectedCount = ref(0)
let timer = null
let seq = 0

const excludedCount = computed(() => items.value.filter((x) => x.excluded).length)
const visible = computed(() => items.value.length > 0)

async function refresh() {
  if (!props.loggedIn) { items.value = []; return }
  const mySeq = ++seq
  loading.value = true
  try {
    const res = await getMemoryPreview({
      sessionId: props.sessionId || undefined,
      agentId: props.agentId || undefined,
      query: props.query || '',
      excludeMemoryIds: props.excludedIds?.length ? props.excludedIds : undefined
    })
    if (mySeq !== seq) return
    items.value = Array.isArray(res?.items) ? res.items : []
    injectedCount.value = Number(res?.injectedCount || 0)
  } catch {
    /* 预览失败不影响输入与发送：保留上一次结果 */
  } finally {
    if (mySeq === seq) loading.value = false
  }
}

function scheduleRefresh() {
  if (timer) clearTimeout(timer)
  // 输入停顿 600ms 再查：每敲一个字都查库没有意义，预览只回答"这一轮会带什么"
  timer = setTimeout(refresh, 600)
}

watch(
  () => [props.loggedIn, props.sessionId, props.agentId, props.excludedIds?.join(',')],
  () => refresh(),
  { immediate: true }
)
watch(() => props.query, scheduleRefresh)
// 切换会话时收起面板：展开的记忆清单属于上一个会话的上下文，留着会挡住新会话的消息
watch(() => props.sessionId, () => { open.value = false })

function onDocClick(e) {
  const target = e.target
  if (open.value && rootEl.value && target instanceof Node && !rootEl.value.contains(target)) open.value = false
}
onMounted(() => document.addEventListener('click', onDocClick, true))
onUnmounted(() => {
  if (timer) clearTimeout(timer)
  document.removeEventListener('click', onDocClick, true)
})

function scopeLabel(scope) {
  return scope === 'AGENT' ? '专家级' : '用户级'
}
</script>

<style scoped>
.mem { position: relative; margin-bottom: 6px; padding: 0 2px; }
.mem-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 2px 9px;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-pill);
  background: var(--dcdr-surface-faint);
  color: var(--dcdr-text-2);
  font-family: inherit;
  font-size: var(--dcdr-fs-2xs);
  cursor: pointer;
  transition: color var(--dcdr-dur) var(--dcdr-ease), border-color var(--dcdr-dur) var(--dcdr-ease);
}
.mem-chip:hover { color: var(--dcdr-accent); border-color: var(--dcdr-accent-line); }
.mem-chip svg { width: 13px; height: 13px; flex: none; }
.mem-chip b { color: var(--dcdr-accent); font-family: var(--dcdr-font-mono); }
.mem-excluded { color: var(--dcdr-warning); }
.mem-chevron { transition: transform var(--dcdr-dur) var(--dcdr-ease); }
.mem-chevron.is-open { transform: rotate(180deg); }
.mem-panel {
  /* 浮在输入区上方: 展开/收起不再顶起输入框, 列表自身滚动, 不遮住芯片 */
  position: absolute;
  left: 0;
  bottom: calc(100% + 8px);
  z-index: 30;
  width: min(620px, 92vw);
  padding: 12px 14px;
  border: 1px solid var(--dcdr-border-strong);
  border-radius: 14px;
  background: var(--dcdr-surface);
  box-shadow: var(--dcdr-shadow-pop);
  animation: mem-pop-in var(--dcdr-dur) var(--dcdr-ease);
}
.mem-panel::after {
  content: '';
  position: absolute;
  left: 28px;
  bottom: -6px;
  width: 11px;
  height: 11px;
  background: var(--dcdr-surface);
  border-right: 1px solid var(--dcdr-border-strong);
  border-bottom: 1px solid var(--dcdr-border-strong);
  transform: rotate(45deg);
}
@keyframes mem-pop-in {
  from { opacity: 0; transform: translateY(6px) scale(0.985); }
  to { opacity: 1; transform: translateY(0) scale(1); }
}
.mem-lead { margin: 0 0 8px; font-size: var(--dcdr-fs-2xs); line-height: var(--dcdr-lh-normal); color: var(--dcdr-text-3); }
.mem-loading { margin-left: 6px; color: var(--dcdr-accent); }
.mem-list { list-style: none; margin: 0; padding: 0 2px 0 0; display: flex; flex-direction: column; gap: 6px; max-height: 196px; overflow-y: auto; }
.mem-item {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 6px 8px;
  border-radius: var(--dcdr-radius-inner);
  background: var(--dcdr-surface-faint);
}
.mem-item.is-excluded { opacity: 0.6; }
.mem-state { flex: none; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-success); padding-top: 1px; }
.mem-item.is-excluded .mem-state { color: var(--dcdr-warning); }
.mem-item.is-budget .mem-state { color: var(--dcdr-text-3); }
.mem-content { flex: 1; min-width: 0; font-size: var(--dcdr-fs-xs); line-height: var(--dcdr-lh-snug); color: var(--dcdr-text-1); word-break: break-word; }
.mem-meta { flex: none; display: flex; flex-direction: column; align-items: flex-end; gap: 1px; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); white-space: nowrap; }
.mem-toggle {
  flex: none;
  padding: 2px 8px;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-pill);
  background: transparent;
  color: var(--dcdr-text-2);
  font-family: inherit;
  font-size: var(--dcdr-fs-2xs);
  cursor: pointer;
}
.mem-toggle:hover:not(:disabled) { color: var(--dcdr-accent); border-color: var(--dcdr-accent-line); }
.mem-empty { margin: 0; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); }
</style>
