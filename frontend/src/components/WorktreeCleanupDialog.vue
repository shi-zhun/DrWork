<template>
  <div v-if="visible" class="wc-mask" @click.self="close">
    <div class="wc-dialog" role="dialog" aria-modal="true" aria-label="清理 Worktree">
      <div class="wc-head">
        <h3>清理 Worktree</h3>
        <button class="wc-close" type="button" aria-label="关闭" :disabled="busy" @click="close">×</button>
      </div>
      <p class="wc-sub">空间：<b>{{ workspace?.name || '' }}</b></p>
      <p class="wc-tip">
        清理将删除所选任务的 worktree 工作目录与任务分支，<b>不可恢复</b>；有未提交改动、未推送提交或无法确认状态的任务默认跳过。
      </p>

      <div class="wc-scope" role="radiogroup" aria-label="清理范围">
        <button class="wc-radio" :class="{ active: scopeAll }" type="button" role="radio"
                :aria-checked="scopeAll" :disabled="busy" @click="scopeAll = true">清理全部</button>
        <button class="wc-radio" :class="{ active: !scopeAll }" type="button" role="radio"
                :aria-checked="!scopeAll" :disabled="busy" @click="scopeAll = false">按时间清理</button>
        <el-select v-if="!scopeAll" v-model="days" class="wc-days" size="small" :disabled="busy"
                   aria-label="清理创建时间超过多少天的任务">
          <el-option v-for="d in CLEANUP_SCOPE_DAYS" :key="d" :label="`${d} 天前创建的任务`" :value="d" />
        </el-select>
        <button class="wc-btn" type="button" :disabled="busy || loading" @click="loadCandidates">
          {{ loading ? '加载中…' : '查看清理详情' }}
        </button>
      </div>

      <p v-if="errorMsg" class="wc-error" role="alert">{{ errorMsg }}</p>

      <div v-if="candidates && candidates.length" class="wc-list">
        <label class="wc-item wc-all">
          <input type="checkbox" :checked="allChecked" :disabled="busy || !cleanableCount"
                 @change="toggleAll" />
          <span>全选可清理项（{{ cleanableCount }} / {{ candidates.length }}）</span>
        </label>
        <label v-for="item in candidates" :key="item.sessionId" class="wc-item"
               :class="{ disabled: !item.cleanable }">
          <input type="checkbox" :checked="selectedIds.includes(item.sessionId)"
                 :disabled="busy || !item.cleanable" @change="toggleOne(item.sessionId)" />
          <span class="wc-main">
            <span class="wc-title">{{ item.title || item.sessionId }}</span>
            <span class="wc-subline mono">
              {{ item.branch }} · 基于 {{ item.baseBranch }} · {{ worktreeStatusLabel(item.status) }}
            </span>
            <span v-if="item.skipReason" class="wc-skip">跳过：{{ item.skipReason }}</span>
          </span>
        </label>
      </div>
      <p v-else-if="candidates" class="wc-empty">没有符合条件的未清理 Worktree 任务。</p>
      <p v-else-if="!loading" class="wc-empty">选择范围后点击「查看清理详情」。</p>

      <div v-if="result" class="wc-result" role="status">
        <div class="wc-result-title">{{ cleanupResultSummary(result) }}</div>
        <div v-for="item in result.items" :key="item.sessionId" class="wc-result-row">
          <span class="mono">{{ item.sessionId }}</span>
          <span v-if="item.cleaned" class="done">已清理</span>
          <span v-else class="skip">跳过：{{ item.skippedReason }}</span>
        </div>
      </div>

      <div class="wc-actions">
        <button class="wc-btn" type="button" :disabled="busy" @click="close">关闭</button>
        <button class="wc-btn wc-danger" type="button" :disabled="busy || !selectedIds.length"
                @click="submit">
          {{ busy ? '清理中…' : `清理选中 ${selectedIds.length} 项` }}
        </button>
      </div>
    </div>
  </div>
</template>

<script setup>
/**
 * 批量清理 Worktree 弹窗（V4.2 worktree-finish，WorkBuddy 口径）：
 * 范围（全部 / 3·7·14·30·60 天）→ 查看清理详情 → 默认只勾可安全清理项（不安全项禁用并显示原因）→ 确认清理并汇总。
 */
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { cleanupWorktrees, getWorktreeCleanupCandidates } from '@/api/worktrees'
import { extractMessage } from '@/api/http'
import {
  CLEANUP_SCOPE_DAYS, cleanupResultSummary, defaultCleanupSelection, worktreeStatusLabel
} from '@/utils/worktree'

const props = defineProps({
  visible: { type: Boolean, default: false },
  workspace: { type: Object, default: null }
})
const emit = defineEmits(['update:visible', 'cleaned'])

const scopeAll = ref(true)
const days = ref(7)
const candidates = ref(null)
const selectedIds = ref([])
const loading = ref(false)
const busy = ref(false)
const errorMsg = ref('')
const result = ref(null)

const cleanableCount = computed(() =>
  (candidates.value || []).filter((i) => i.cleanable).length
)
const allChecked = computed(() => {
  const ids = defaultCleanupSelection(candidates.value)
  return ids.length > 0 && ids.every((id) => selectedIds.value.includes(id))
})

function toggleOne(sessionId) {
  const i = selectedIds.value.indexOf(sessionId)
  if (i >= 0) selectedIds.value.splice(i, 1)
  else selectedIds.value.push(sessionId)
}

function toggleAll() {
  selectedIds.value = allChecked.value ? [] : defaultCleanupSelection(candidates.value)
}

async function loadCandidates() {
  if (!props.workspace?.id) return
  loading.value = true
  errorMsg.value = ''
  result.value = null
  try {
    const res = await getWorktreeCleanupCandidates(props.workspace.id, scopeAll.value ? null : days.value)
    candidates.value = res?.items || []
    selectedIds.value = defaultCleanupSelection(candidates.value)
  } catch (e) {
    candidates.value = null
    selectedIds.value = []
    errorMsg.value = extractMessage(e) || '加载清理候选失败'
  } finally {
    loading.value = false
  }
}

async function submit() {
  if (busy.value || !selectedIds.value.length) return
  busy.value = true
  errorMsg.value = ''
  try {
    const res = await cleanupWorktrees(props.workspace.id, [...selectedIds.value])
    result.value = res
    ElMessage.success(cleanupResultSummary(res))
    emit('cleaned', res)
    // 刷新候选，让已清理项消失、剩余可清理项重新计算
    const res2 = await getWorktreeCleanupCandidates(props.workspace.id,
      scopeAll.value ? null : days.value)
    candidates.value = res2?.items || []
    selectedIds.value = defaultCleanupSelection(candidates.value)
  } catch (e) {
    errorMsg.value = extractMessage(e) || '清理失败'
  } finally {
    busy.value = false
  }
}

function close() {
  if (busy.value) return
  emit('update:visible', false)
}

watch(() => props.visible, (v) => {
  if (!v) return
  scopeAll.value = true
  days.value = 7
  candidates.value = null
  selectedIds.value = []
  result.value = null
  errorMsg.value = ''
  loadCandidates()
})
</script>

<style scoped>
.wc-mask {
  position: fixed; inset: 0; background: var(--dcdr-mask);
  display: flex; align-items: center; justify-content: center; z-index: var(--dcdr-z-modal);
}
.wc-dialog {
  width: min(640px, 94vw); max-height: 86vh; overflow: auto; box-sizing: border-box;
  background: var(--dcdr-surface); border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-card); box-shadow: var(--dcdr-shadow-pop); padding: 18px 20px;
  display: flex; flex-direction: column; gap: 8px;
}
.wc-head { display: flex; align-items: center; justify-content: space-between; }
.wc-head h3 { margin: 0; font-size: var(--dcdr-fs-md); color: var(--dcdr-text-1); }
.wc-close { border: none; background: transparent; font-size: var(--dcdr-fs-xl); cursor: pointer; color: var(--dcdr-text-3); line-height: 1; }
.wc-close:hover { color: var(--dcdr-text-1); }
.wc-sub { margin: 0; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-2); }
.wc-tip { margin: 0; font-size: var(--dcdr-fs-xs); line-height: 1.6; color: var(--dcdr-text-2); }
.wc-scope { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
.wc-radio {
  height: 30px; padding: 0 12px; border-radius: var(--dcdr-radius-inner);
  border: 1px solid var(--dcdr-border); background: var(--dcdr-surface-2);
  color: var(--dcdr-text-2); font-size: var(--dcdr-fs-xs); cursor: pointer;
}
.wc-radio.active { border-color: var(--dcdr-accent); background: var(--dcdr-accent-wash); color: var(--dcdr-accent); }
.wc-radio:disabled { opacity: .55; cursor: default; }
.wc-days { width: 190px; }
.wc-btn {
  height: 32px; padding: 0 12px; border-radius: var(--dcdr-radius-inner);
  border: 1px solid var(--dcdr-border); background: var(--dcdr-surface-2);
  color: var(--dcdr-text-1); font-size: var(--dcdr-fs-xs); cursor: pointer;
}
.wc-scope .wc-btn { margin-left: auto; height: 30px; }
.wc-btn:hover { border-color: var(--dcdr-accent-line); }
.wc-btn:disabled { opacity: .5; cursor: default; }
.wc-danger { color: var(--dcdr-danger); border-color: var(--dcdr-danger); background: transparent; }
.wc-list {
  display: flex; flex-direction: column; gap: 4px; max-height: 36vh; overflow: auto;
  padding: 6px; border: 1px solid var(--dcdr-border); border-radius: var(--dcdr-radius-inner);
  background: var(--dcdr-surface-faint);
}
.wc-item { display: flex; align-items: flex-start; gap: 8px; padding: 5px 6px; border-radius: var(--dcdr-radius-inner); font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-1); cursor: pointer; }
.wc-item:hover { background: var(--dcdr-hover); }
.wc-item.disabled { opacity: .7; cursor: default; }
.wc-item input { margin-top: 2px; accent-color: var(--dcdr-accent); }
.wc-all { border-bottom: 1px solid var(--dcdr-border); border-radius: 0; padding-bottom: 8px; margin-bottom: 2px; }
.wc-main { display: flex; flex-direction: column; gap: 2px; min-width: 0; }
.wc-title { font-weight: var(--dcdr-fw-medium); }
.wc-subline { font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.wc-skip { font-size: var(--dcdr-fs-2xs); color: var(--dcdr-warning); }
.wc-empty { margin: 0; padding: 12px; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); text-align: center; }
.wc-result { padding: 8px 10px; border-radius: var(--dcdr-radius-inner); background: var(--dcdr-hover); font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-1); display: flex; flex-direction: column; gap: 3px; }
.wc-result-title { font-weight: var(--dcdr-fw-semibold); }
.wc-result-row { display: flex; gap: 8px; flex-wrap: wrap; color: var(--dcdr-text-2); }
.wc-result-row .done { color: var(--dcdr-success); }
.wc-result-row .skip { color: var(--dcdr-warning); }
.wc-error { margin: 0; font-size: var(--dcdr-fs-xs); line-height: 1.5; color: var(--dcdr-danger); }
.wc-actions { display: flex; justify-content: flex-end; gap: 8px; margin-top: 4px; }
.wc-btn:focus-visible, .wc-radio:focus-visible, .wc-close:focus-visible { outline: 2px solid var(--dcdr-accent-line); outline-offset: 1px; }
.mono { font-family: var(--dcdr-font-mono); }
</style>
