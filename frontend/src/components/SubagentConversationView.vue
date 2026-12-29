<template>
  <div class="sc-view" role="region" aria-label="子任务（只读）">
    <div class="sc-head">
      <button class="sc-back" type="button" @click="$emit('back')">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <path d="M15 5l-7 7 7 7" />
        </svg>
        返回主对话
      </button>
      <div class="sc-title">
        <span class="sc-kicker">子任务详情 · 只读</span>
        <h2 :title="title">{{ title }}</h2>
      </div>
      <div class="sc-meta">
        <span class="sc-status" :class="'is-' + status">{{ statusLabel }}</span>
        <span v-if="detail?.run" class="sc-stat">
          内部 {{ detail.run.rounds }} 轮 · {{ detail.run.toolCalls }} 次工具 · {{ detail.run.tokens }} token
        </span>
      </div>
    </div>

    <div ref="bodyEl" class="sc-body">
      <div v-if="loading" class="sc-state">正在加载子任务详情…</div>
      <div v-else-if="error" class="sc-state sc-error">{{ error }}</div>
      <div v-else class="sc-messages">
        <MessageBubble
          v-for="m in viewMessages"
          :key="m.id"
          :msg="m"
          :session-id="sessionId"
          :streaming="false"
          :readonly="true"
          :retryable="false"
        />
        <div v-if="reportEffect" class="sc-report">
          <div class="sc-report-label">子任务结案报告</div>
          <SubagentReport v-if="reportEffect.kind === 'task'" :effect="reportEffect" />
          <div v-else-if="reportEffect.kind === 'error'" class="sc-fail">{{ reportEffect.message }}</div>
        </div>
      </div>
    </div>

    <div class="sc-foot" aria-label="子任务只读，不能继续对话">
      <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <rect x="5" y="10.5" width="14" height="10" rx="2" />
        <path d="M8 10.5V7.8a4 4 0 018 0v2.7" />
      </svg>
      <span>子任务只读，不能继续对话</span>
      <span class="sc-foot-hint">返回主对话后继续输入</span>
    </div>
  </div>
</template>

<script setup>
/**
 * 子任务只读详情（V4.1 delta）。
 * <p>从输入框上方的子任务面板点击任务进入：按主对话的 MessageBubble / 思考流样式
 * 回放子任务 prompt、思考、工具往返与最终结案报告；底部是静态只读提示，没有输入框，
 * 不提供任何发送/继续入口。
 */
import { computed, nextTick, ref, watch } from 'vue'
import { getSubagentDetail } from '@/api'
import MessageBubble from '@/components/MessageBubble.vue'
import SubagentReport from '@/components/SubagentReport.vue'
import { describeEffect } from '@/utils/toolEffect'
import { buildSubagentViewMessages } from '@/utils/subagents'

const props = defineProps({
  sessionId: { type: String, required: true },
  runId: { type: String, required: true },
  description: { type: String, default: '' }
})
defineEmits(['back'])

const loading = ref(true)
const error = ref('')
const detail = ref(null)
const bodyEl = ref(null)
let loadSeq = 0

async function load() {
  const seq = ++loadSeq
  loading.value = true
  error.value = ''
  detail.value = null
  try {
    const res = await getSubagentDetail(props.sessionId, props.runId)
    if (seq !== loadSeq) return
    detail.value = res || null
    await nextTick()
    if (bodyEl.value) bodyEl.value.scrollTop = 0
  } catch (e) {
    if (seq !== loadSeq) return
    error.value = e?.message || '读取子任务详情失败'
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

watch(() => [props.sessionId, props.runId], load, { immediate: true })

const title = computed(() => detail.value?.run?.description || props.description || '子任务')
const status = computed(() => detail.value?.run?.status || 'done')
const statusLabel = computed(() => ({
  done: '已完成', failed: '失败', cancelled: '已取消', running: '运行中'
})[status.value] || status.value)
const viewMessages = computed(() => buildSubagentViewMessages(detail.value, props.sessionId))
const reportEffect = computed(() => detail.value?.report ? describeEffect('task', detail.value.report) : null)
</script>

<style scoped>
.sc-view {
  position: absolute;
  inset: 0;
  z-index: 25;
  display: flex;
  flex-direction: column;
  background: var(--dcdr-bg);
}
.sc-head {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 12px 24px;
  border-bottom: 1px solid var(--dcdr-border);
  background: var(--dcdr-surface-faint);
  flex: none;
}
.sc-back {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  flex: none;
  padding: 5px 10px;
  border: 1px solid var(--dcdr-border);
  border-radius: 8px;
  background: var(--dcdr-surface);
  color: var(--dcdr-text-2);
  font-size: var(--dcdr-fs-xs);
  font-family: inherit;
  cursor: pointer;
  transition: color var(--dcdr-dur) var(--dcdr-ease), border-color var(--dcdr-dur) var(--dcdr-ease), background-color var(--dcdr-dur) var(--dcdr-ease);
}
.sc-back:hover { color: var(--dcdr-accent); border-color: var(--dcdr-accent-line); background: var(--dcdr-accent-wash); }
.sc-back svg { width: 13px; height: 13px; }
.sc-back:focus-visible { outline: 1px solid var(--dcdr-accent-line); outline-offset: 2px; }
.sc-title { min-width: 0; }
.sc-kicker { display: block; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); margin-bottom: 2px; }
.sc-title h2 {
  margin: 0;
  font-size: var(--dcdr-fs-md);
  font-weight: var(--dcdr-fw-semibold);
  color: var(--dcdr-text-1);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.sc-meta { margin-left: auto; display: flex; align-items: center; gap: 10px; flex: none; }
.sc-status {
  padding: 1px 8px;
  border-radius: var(--dcdr-radius-pill);
  border: 1px solid var(--dcdr-border);
  font-size: var(--dcdr-fs-2xs);
  color: var(--dcdr-text-2);
}
.sc-status.is-done { color: var(--dcdr-success); border-color: color-mix(in srgb, var(--dcdr-success) 35%, transparent); }
.sc-status.is-failed { color: var(--dcdr-danger); border-color: color-mix(in srgb, var(--dcdr-danger) 35%, transparent); }
.sc-status.is-cancelled { color: var(--dcdr-text-3); }
.sc-stat { font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); font-variant-numeric: tabular-nums; }
.sc-body { flex: 1 1 0; min-height: 0; overflow-y: auto; padding: 24px 32px 12px; }
.sc-messages { max-width: var(--chat-col-w, 900px); margin: 0 auto; }
.sc-state { max-width: var(--chat-col-w, 900px); margin: 24px auto; font-size: var(--dcdr-fs-sm); color: var(--dcdr-text-3); }
.sc-error { color: var(--dcdr-danger); }
.sc-report {
  margin: 4px 0 16px 54px;
  padding: 10px 12px;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-inner, 10px);
  background: var(--dcdr-surface-faint);
}
.sc-report-label { font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); margin-bottom: 6px; }
.sc-fail { font-size: var(--dcdr-fs-xs); color: var(--dcdr-danger); line-height: 1.6; }
.sc-foot {
  display: flex;
  align-items: center;
  gap: 8px;
  flex: none;
  max-width: 860px;
  width: calc(100% - 48px);
  margin: 0 auto 16px;
  padding: 11px 14px;
  border: 1px dashed var(--dcdr-border);
  border-radius: var(--dcdr-radius-inner, 10px);
  background: var(--dcdr-surface-faint);
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-sm);
  cursor: not-allowed;
  user-select: none;
}
.sc-foot svg { width: 15px; height: 15px; flex: none; }
.sc-foot-hint { margin-left: auto; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
@media (max-width: 768px) {
  .sc-head { padding: 10px 14px; flex-wrap: wrap; }
  .sc-meta { margin-left: 0; width: 100%; }
  .sc-body { padding: 16px 14px 10px; }
  .sc-report { margin-left: 0; }
  .sc-foot { width: calc(100% - 28px); }
}
</style>
