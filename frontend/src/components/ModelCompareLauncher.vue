<template>
  <span class="compare-entry">
    <button
      v-if="loggedIn"
      class="compare-btn"
      type="button"
      title="双模型对比：同一个问题并排问两个模型（不写入会话）"
      aria-label="双模型对比"
      @click="openDialog"
    >
      <svg viewBox="0 0 24 24" fill="none" aria-hidden="true">
        <rect x="3.4" y="5" width="7.2" height="14" rx="1.8" stroke="currentColor" stroke-width="1.7" />
        <rect x="13.4" y="5" width="7.2" height="14" rx="1.8" stroke="currentColor" stroke-width="1.7" />
        <path d="M12 3.6v16.8" stroke="currentColor" stroke-width="1.4" stroke-dasharray="2 2.2" stroke-linecap="round" />
      </svg>
    </button>

    <el-dialog v-model="visible" title="双模型并排对比" width="min(1120px, 96vw)" align-center append-to-body>
      <div class="cmp-setup">
        <label class="cmp-label" for="cmp-prompt">要对比的问题（只用于这次对比，不写入会话）</label>
        <el-input
          id="cmp-prompt"
          v-model="prompt"
          type="textarea"
          :rows="3"
          maxlength="4000"
          placeholder="输入要对比的问题，或从当前输入框草稿带入"
        />
        <div class="cmp-controls">
          <div class="cmp-model">
            <span class="cmp-model-label">模型 A</span>
            <el-select v-model="modelA" placeholder="选择模型 A" filterable>
              <el-option v-for="m in chatModels" :key="m.key" :label="m.label || m.key" :value="m.key" />
            </el-select>
          </div>
          <div class="cmp-model">
            <span class="cmp-model-label">模型 B</span>
            <el-select v-model="modelB" placeholder="选择模型 B" filterable>
              <el-option v-for="m in chatModels" :key="m.key" :label="m.label || m.key" :value="m.key" />
            </el-select>
          </div>
          <el-button class="cmp-run" type="primary" :loading="running" :disabled="!canRun" @click="run">
            {{ running ? '对比中…' : '开始对比' }}
          </el-button>
        </div>
        <p class="cmp-hint">
          同一问题并行调用两个模型，各显示答案、耗时与 token。单边失败不影响另一边；每次对比都会单独记入「模型对比」成本。
        </p>
      </div>

      <div v-if="results.length" class="cmp-results">
        <article v-for="(r, idx) in results" :key="(r.model || 'result') + idx" class="cmp-card">
          <header class="cmp-card-head">
            <b>{{ labelOf(r.model) }}</b>
            <span v-if="r.latencyMs" class="cmp-meta">{{ r.latencyMs }} ms</span>
            <span v-if="r.promptTokens != null" class="cmp-meta">{{ r.promptTokens }} → {{ r.completionTokens || 0 }} tokens</span>
          </header>
          <div v-if="r.latencyMs != null && !r.error" class="cmp-speed" aria-hidden="true">
            <span class="cmp-speed-fill" :class="{ 'is-slow': results.length > 1 && r.latencyMs >= maxLatency }" :style="{ width: speedWidth(r.latencyMs) }" />
          </div>
          <div v-if="r.error" class="cmp-error">{{ r.error }}</div>
          <div v-else class="msg-bubble cmp-md" v-html="renderContent(r.content)" />
          <footer v-if="!r.error" class="cmp-card-foot">
            <el-button size="small" @click="copy(r)">复制回答</el-button>
            <el-button size="small" type="primary" plain @click="adopt(r)">采用为草稿</el-button>
          </footer>
        </article>
      </div>
      <p v-else-if="!running" class="cmp-empty">选择两个不同的模型，输入问题后点击「开始对比」。</p>
    </el-dialog>
  </span>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { compareModels, extractMessage } from '@/api'
import { useMarkdown } from '@/composables/useMarkdown'

const props = defineProps({
  models: { type: Array, default: () => [] },
  currentModel: { type: String, default: '' },
  draft: { type: String, default: '' },
  loggedIn: { type: Boolean, default: false }
})
const emit = defineEmits(['adopt'])

const { renderMarkdown } = useMarkdown()

const visible = ref(false)
const prompt = ref('')
const modelA = ref('')
const modelB = ref('')
const running = ref(false)
const results = ref([])

const chatModels = computed(() => (props.models || []).filter((m) => m && m.key && m.type === 'CHAT'))
const canRun = computed(() => !!prompt.value.trim() && !!modelA.value && !!modelB.value && modelA.value !== modelB.value)
const maxLatency = computed(() => Math.max(1, ...results.value.map((r) => Number(r.latencyMs) || 0)))

function keys() {
  return chatModels.value.map((m) => m.key)
}

function openDialog() {
  visible.value = true
  results.value = []
  prompt.value = props.draft || ''
  const list = keys()
  if (!list.includes(modelA.value)) {
    modelA.value = list.includes(props.currentModel) ? props.currentModel : (list[0] || '')
  }
  if (!list.includes(modelB.value) || modelB.value === modelA.value) {
    modelB.value = list.find((k) => k !== modelA.value) || ''
  }
}

watch(modelA, (next) => {
  if (modelB.value === next) {
    modelB.value = keys().find((k) => k !== next) || ''
  }
})

async function run() {
  if (!canRun.value || running.value) return
  running.value = true
  results.value = []
  try {
    const list = await compareModels({ message: prompt.value.trim(), modelA: modelA.value, modelB: modelB.value })
    results.value = Array.isArray(list) ? list : []
  } catch (e) {
    ElMessage.error(extractMessage(e) || '对比失败')
  } finally {
    running.value = false
  }
}

function labelOf(key) {
  const m = (props.models || []).find((x) => x.key === key)
  return m?.label || key || '模型'
}

function renderContent(content) {
  return content ? renderMarkdown(content) : '<p>（空回答）</p>'
}

function speedWidth(latencyMs) {
  const pct = Math.round(((Number(latencyMs) || 0) / maxLatency.value) * 100)
  return `${Math.max(6, Math.min(100, pct))}%`
}

function adopt(r) {
  if (!r || r.error || !r.content) return
  emit('adopt', r.content)
  visible.value = false
  ElMessage.success('已填入输入框草稿')
}

async function copy(r) {
  try {
    await navigator.clipboard.writeText(r.content || '')
    ElMessage.success('已复制回答')
  } catch {
    ElMessage.error('复制失败，请手动选择文本')
  }
}
</script>

<style scoped src="@/styles/bubble.css"></style>

<style scoped>
.compare-entry { display: inline-flex; }
.compare-btn {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  border-radius: 9px;
  border: none;
  background: var(--dcdr-bg-subtle);
  color: var(--dcdr-text-2);
  cursor: pointer;
  transition:
    background var(--dcdr-dur) var(--dcdr-ease),
    color var(--dcdr-dur) var(--dcdr-ease);
}
.compare-btn:hover { background: var(--dcdr-accent-wash); color: var(--dcdr-accent); }
.compare-btn svg { width: 16px; height: 16px; }
.cmp-setup { display: flex; flex-direction: column; gap: 8px; }
.cmp-label { font-size: var(--dcdr-fs-sm); color: var(--dcdr-text-2); }
.cmp-controls { display: flex; align-items: flex-end; gap: 12px; flex-wrap: wrap; }
.cmp-model { display: flex; flex-direction: column; gap: 4px; min-width: 220px; flex: 1; }
.cmp-model-label { font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); }
.cmp-hint { margin: 0; font-size: var(--dcdr-fs-xs); line-height: var(--dcdr-lh-normal); color: var(--dcdr-text-3); }
.cmp-results { display: grid; grid-template-columns: minmax(0, 1fr) minmax(0, 1fr); gap: 12px; margin-top: 16px; }
.cmp-card {
  display: flex;
  flex-direction: column;
  min-width: 0;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-inner);
  background: var(--dcdr-surface-faint);
  overflow: hidden;
}
.cmp-card-head {
  display: flex;
  align-items: baseline;
  gap: 8px;
  padding: 10px 12px;
  border-bottom: 1px solid var(--dcdr-border);
  font-size: var(--dcdr-fs-sm);
  color: var(--dcdr-text-1);
}
.cmp-meta { font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
.cmp-speed { height: 4px; margin: 0 12px 4px; border-radius: 2px; background: var(--dcdr-hover); overflow: hidden; }
.cmp-speed-fill { display: block; height: 100%; border-radius: 2px; background: var(--dcdr-accent); }
.cmp-speed-fill.is-slow { background: var(--dcdr-warning); }
.cmp-md { padding: 8px 12px; max-height: 46vh; overflow: auto; font-size: var(--dcdr-fs-sm); line-height: var(--dcdr-lh-normal); color: var(--dcdr-text-1); }
.cmp-md :deep(p:first-child) { margin-top: 0; }
.cmp-error { padding: 12px; font-size: var(--dcdr-fs-sm); color: var(--dcdr-danger); word-break: break-word; }
.cmp-card-foot { display: flex; justify-content: flex-end; padding: 8px 12px; border-top: 1px solid var(--dcdr-border); }
.cmp-empty { margin: 18px 0 4px; text-align: center; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); }
@media (max-width: 760px) {
  .cmp-results { grid-template-columns: 1fr; }
}
</style>
