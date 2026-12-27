<template>
  <div v-if="visible" class="wd-mask" @click.self="close">
    <div class="wd-dialog" role="dialog" aria-modal="true" aria-label="Worktree 收尾">
      <div class="wd-head">
        <h3>Worktree 收尾</h3>
        <button class="wd-close" type="button" aria-label="关闭" :disabled="busy" @click="close">×</button>
      </div>

      <p v-if="loading && !detail" class="wd-hint">加载中…</p>
      <template v-else-if="detail">
        <div class="wd-meta">
          <span class="wd-chip" :class="'st-' + status">{{ worktreeStatusLabel(status) }}</span>
          <b class="mono">{{ detail.branch }}</b>
          <span class="wd-muted">基于 <span class="mono">{{ baseLabel }}</span></span>
          <span v-if="detail.dirty" class="wd-warn">
            未提交：{{ detail.staged }} 暂存 / {{ detail.unstaged }} 修改 / {{ detail.untracked }} 未跟踪
          </span>
        </div>
        <div class="wd-path mono" :title="detail.path">{{ detail.path }}</div>
        <p v-if="errorMsg" class="wd-error" role="alert">{{ errorMsg }}</p>

        <div v-if="status === 'cleaned'" class="wd-hint">
          该 Worktree 已清理：工作目录与任务分支已删除，会话与记录保留，可继续查看历史对话。
        </div>
        <template v-else>
          <div class="wd-main">
            <div class="wd-files">
              <div class="wd-sec-head">
                <span>相对基础分支的改动（{{ changes?.fileCount ?? detail.changedFiles }}）</span>
                <button v-if="status === 'active' && files.length" class="wd-link" type="button" @click="toggleAll">
                  {{ allChecked ? '取消全选' : '全选' }}
                </button>
              </div>
              <div class="wd-file-list">
                <div v-for="c in files" :key="c.path" class="wd-file" :class="{ active: activePath === c.path }">
                  <input v-if="status === 'active'" v-model="selectedPaths" type="checkbox" :value="c.path"
                         :aria-label="`选择提交 ${c.path}`" />
                  <button class="wd-file-btn" type="button" @click="openFile(c.path)">
                    <span class="wd-tag">{{ changeLabel(c) }}</span>
                    <span class="wd-file-path mono">{{ c.path }}</span>
                    <span class="wd-stat"><i class="add">+{{ c.added }}</i><i class="del">-{{ c.removed }}</i></span>
                  </button>
                </div>
                <p v-if="!files.length" class="wd-hint">相对基础分支没有改动。</p>
                <p v-if="changes?.truncated" class="wd-hint">改动文件过多，仅显示前 {{ files.length }} 条</p>
              </div>
            </div>
            <div class="wd-diff">
              <WorktreeDiffPanel :path="activePath" :diff="diff" :loading="diffLoading" :error="diffError" />
            </div>
          </div>

          <div v-if="status === 'active'" class="wd-commit">
            <div class="wd-sec-head">
              <span>提交到任务分支</span>
              <span v-if="!detail.dirty" class="wd-muted">工作区干净，无需提交</span>
            </div>
            <div v-if="detail.dirty" class="wd-commit-row">
              <input v-model="commitMessage" class="wd-input" type="text" placeholder="提交信息（必填）"
                     aria-label="提交信息" :disabled="busy" />
              <button class="wd-btn wd-primary" type="button" :disabled="busy || !selectedPaths.length" @click="doCommit">
                {{ busy ? '处理中…' : '提交' }}
              </button>
            </div>
          </div>

          <div class="wd-actions">
            <template v-if="status === 'active'">
              <button class="wd-btn wd-danger" type="button" :disabled="busy" @click="doCleanup(false)">
                丢弃并清理
              </button>
              <button class="wd-btn wd-primary" type="button" :disabled="busy || !detail.canMerge"
                      :title="detail.mergeBlockReason || '合并回基础分支'" @click="doMerge">
                合并回基础分支
              </button>
            </template>
            <template v-else-if="status === 'merged'">
              <button class="wd-btn" type="button" :disabled="busy" @click="doCleanup(false)">清理 Worktree</button>
            </template>
          </div>
          <p v-if="status === 'active' && detail.mergeBlockReason" class="wd-hint">
            合并条件：{{ detail.mergeBlockReason }}
          </p>
          <div v-if="status === 'merged' && detail.skipReason" class="wd-skip">
            <span class="wd-hint">清理提示：{{ detail.skipReason }}</span>
            <button class="wd-btn wd-danger" type="button" :disabled="busy" @click="doCleanup(true)">强制清理</button>
          </div>
          <div v-if="status === 'active' && cleanupBlockedReason" class="wd-skip">
            <span class="wd-hint">无法直接清理：{{ cleanupBlockedReason }}</span>
            <button class="wd-btn wd-danger" type="button" :disabled="busy" @click="doCleanup(true)">
              强制清理（丢弃改动）
            </button>
          </div>
        </template>
      </template>
      <p v-else-if="errorMsg" class="wd-error" role="alert">{{ errorMsg }}</p>

      <div class="wd-foot">
        <button class="wd-btn" type="button" :disabled="busy" @click="close">关闭</button>
      </div>
    </div>
  </div>
</template>

<script setup>
/**
 * Worktree 收尾弹窗（V4.2 worktree-finish）：
 * 改动列表 + diff 预览 + 提交（默认全选/提交信息必填）+ 合并回基础分支（二次确认）+ 丢弃清理（二次确认，失败可强制清理）。
 * 危险/不可恢复操作均二次确认；状态以服务端 detail 为准，操作成功后 emit updated 让父组件刷新会话列表。
 */
import { computed, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  cleanupWorktree, commitWorktree, getWorktreeChanges, getWorktreeDetail,
  getWorktreeDiff, mergeWorktree
} from '@/api/worktrees'
import { extractMessage } from '@/api/http'
import { changeLabel, validateCommitMessage } from '@/utils/gitBranch'
import { worktreeStatusLabel } from '@/utils/worktree'
import WorktreeDiffPanel from '@/components/WorktreeDiffPanel.vue'

const props = defineProps({
  visible: { type: Boolean, default: false },
  sessionId: { type: String, default: '' },
  worktree: { type: Object, default: null }
})
const emit = defineEmits(['update:visible', 'updated'])

const detail = ref(null)
const changes = ref(null)
const loading = ref(false)
const busy = ref(false)
const errorMsg = ref('')
const activePath = ref('')
const diff = ref(null)
const diffLoading = ref(false)
const diffError = ref('')
const commitMessage = ref('')
const selectedPaths = ref([])
const cleanupBlockedReason = ref('')
let loadSeq = 0

const status = computed(() => detail.value?.status || props.worktree?.status || 'active')
const baseLabel = computed(() => {
  const d = detail.value
  if (!d) return props.worktree?.baseBranch || ''
  return d.baseRemote ? `${d.baseRemote}/${d.baseBranch}` : d.baseBranch
})
const files = computed(() => changes.value?.files || [])
const allChecked = computed(() =>
  files.value.length > 0 && selectedPaths.value.length === files.value.length
)

async function loadAll() {
  if (!props.sessionId) return
  const seq = ++loadSeq
  loading.value = true
  errorMsg.value = ''
  cleanupBlockedReason.value = ''
  try {
    const d = await getWorktreeDetail(props.sessionId)
    if (seq !== loadSeq) return
    detail.value = d
    if (d.status === 'cleaned') {
      changes.value = { fileCount: 0, truncated: false, files: [] }
      selectedPaths.value = []
      activePath.value = ''
      diff.value = null
      return
    }
    const c = await getWorktreeChanges(props.sessionId)
    if (seq !== loadSeq) return
    changes.value = c
    selectedPaths.value = (c?.files || []).map((f) => f.path)
    if (activePath.value && !selectedPaths.value.includes(activePath.value)) {
      activePath.value = ''
      diff.value = null
    }
  } catch (e) {
    if (seq === loadSeq) errorMsg.value = extractMessage(e) || '加载 Worktree 详情失败'
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

function toggleAll() {
  selectedPaths.value = allChecked.value ? [] : files.value.map((f) => f.path)
}

async function openFile(path) {
  activePath.value = path
  diff.value = null
  diffError.value = ''
  diffLoading.value = true
  try {
    const res = await getWorktreeDiff(props.sessionId, path)
    if (activePath.value === path) diff.value = res
  } catch (e) {
    if (activePath.value === path) diffError.value = extractMessage(e) || '加载 diff 失败'
  } finally {
    if (activePath.value === path) diffLoading.value = false
  }
}

async function finishAction(successMsg) {
  ElMessage.success(successMsg)
  await loadAll()
  if (detail.value) emit('updated', detail.value)
}

async function doCommit() {
  if (busy.value) return
  const msgErr = validateCommitMessage(commitMessage.value)
  if (msgErr) {
    errorMsg.value = msgErr
    return
  }
  if (!selectedPaths.value.length) {
    errorMsg.value = '至少勾选一个要提交的文件'
    return
  }
  busy.value = true
  errorMsg.value = ''
  try {
    await commitWorktree(props.sessionId, {
      message: commitMessage.value.trim(),
      paths: [...selectedPaths.value]
    })
    commitMessage.value = ''
    await finishAction('已提交到任务分支')
  } catch (e) {
    errorMsg.value = extractMessage(e) || '提交失败'
  } finally {
    busy.value = false
  }
}

async function doMerge() {
  if (busy.value || !detail.value?.canMerge) return
  try {
    await ElMessageBox.confirm(
      `确定将 ${detail.value.branch} 合并回基础分支「${detail.value.baseBranch}」？需要空间当前位于该分支且无未提交改动。`,
      '合并 Worktree', { type: 'warning', confirmButtonText: '合并', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  busy.value = true
  errorMsg.value = ''
  try {
    await mergeWorktree(props.sessionId)
    await finishAction('已合并回基础分支')
  } catch (e) {
    errorMsg.value = extractMessage(e) || '合并失败'
  } finally {
    busy.value = false
  }
}

async function doCleanup(force) {
  if (busy.value) return
  const text = force
    ? '将强制删除 worktree 目录与任务分支，未提交改动或未推送提交可能丢失，不可恢复。确定继续？'
    : '确定清理此 Worktree？将删除工作目录与任务分支，此操作不可恢复。'
  try {
    await ElMessageBox.confirm(text, force ? '强制清理 Worktree' : '清理 Worktree',
      { type: 'warning', confirmButtonText: force ? '强制清理' : '清理', cancelButtonText: '取消' })
  } catch {
    return
  }
  busy.value = true
  errorMsg.value = ''
  if (!force) cleanupBlockedReason.value = ''
  try {
    await cleanupWorktree(props.sessionId, force)
    await finishAction('已清理 Worktree')
  } catch (e) {
    const msg = extractMessage(e) || '清理失败'
    errorMsg.value = msg
    if (!force) cleanupBlockedReason.value = msg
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
  detail.value = null
  changes.value = null
  commitMessage.value = ''
  activePath.value = ''
  diff.value = null
  cleanupBlockedReason.value = ''
  errorMsg.value = ''
  loadAll()
})
watch(() => props.sessionId, () => {
  if (props.visible) loadAll()
})
</script>

<style scoped>
.wd-mask {
  position: fixed; inset: 0; background: var(--dcdr-mask);
  display: flex; align-items: center; justify-content: center; z-index: var(--dcdr-z-modal);
}
.wd-dialog {
  width: min(920px, 94vw); max-height: 88vh; overflow: auto; box-sizing: border-box;
  background: var(--dcdr-surface); border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-card); box-shadow: var(--dcdr-shadow-pop); padding: 16px 18px;
  display: flex; flex-direction: column; gap: 8px;
}
.wd-head { display: flex; align-items: center; justify-content: space-between; }
.wd-head h3 { margin: 0; font-size: var(--dcdr-fs-md); color: var(--dcdr-text-1); }
.wd-close {
  border: none; background: transparent; font-size: var(--dcdr-fs-xl); cursor: pointer;
  color: var(--dcdr-text-3); line-height: 1;
}
.wd-close:hover { color: var(--dcdr-text-1); }
.wd-close:disabled { opacity: .5; cursor: default; }
.wd-meta { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; font-size: var(--dcdr-fs-sm); color: var(--dcdr-text-1); }
.wd-chip { padding: 1px 8px; border-radius: var(--dcdr-radius-pill); font-size: var(--dcdr-fs-2xs); background: var(--dcdr-accent-wash); color: var(--dcdr-accent); }
.wd-chip.st-merged { background: var(--dcdr-hover); color: var(--dcdr-success); }
.wd-chip.st-cleaned { background: var(--dcdr-hover); color: var(--dcdr-text-3); }
.wd-muted { font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); }
.wd-warn { font-size: var(--dcdr-fs-xs); color: var(--dcdr-warning); }
.wd-path { font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.wd-main { display: grid; grid-template-columns: minmax(220px, 38%) minmax(0, 1fr); gap: 10px; min-height: 240px; max-height: 48vh; }
.wd-files, .wd-diff {
  display: flex; flex-direction: column; min-height: 0; min-width: 0; overflow: auto;
  border: 1px solid var(--dcdr-border); border-radius: var(--dcdr-radius-inner); background: var(--dcdr-surface-faint);
}
.wd-sec-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-2); }
.wd-files .wd-sec-head { padding: 6px 8px 0; }
.wd-file-list { display: flex; flex-direction: column; gap: 2px; padding: 4px; }
.wd-file { display: flex; align-items: center; gap: 4px; border-radius: var(--dcdr-radius-inner); padding: 0 4px; }
.wd-file.active { background: var(--dcdr-accent-wash); }
.wd-file-btn {
  display: flex; align-items: center; gap: 6px; flex: 1; min-width: 0; padding: 5px 4px;
  border: none; background: transparent; color: var(--dcdr-text-1); cursor: pointer; text-align: left;
  font-size: var(--dcdr-fs-xs);
}
.wd-tag { flex: none; padding: 0 6px; border-radius: var(--dcdr-radius-pill); background: var(--dcdr-hover); color: var(--dcdr-text-2); font-size: var(--dcdr-fs-2xs); }
.wd-file-path { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.wd-stat { flex: none; display: inline-flex; gap: 4px; font-size: var(--dcdr-fs-2xs); font-style: normal; }
.wd-stat .add { color: var(--dcdr-success); font-style: normal; }
.wd-stat .del { color: var(--dcdr-danger); font-style: normal; }
.wd-commit { display: flex; flex-direction: column; gap: 6px; padding-top: 4px; }
.wd-commit-row { display: flex; gap: 8px; align-items: center; }
.wd-input {
  flex: 1; min-width: 0; height: 32px; padding: 0 10px; box-sizing: border-box;
  border: 1px solid var(--dcdr-border); border-radius: var(--dcdr-radius-inner);
  background: var(--dcdr-surface-2); color: var(--dcdr-text-1); font-size: var(--dcdr-fs-sm);
}
.wd-actions { display: flex; justify-content: flex-end; gap: 8px; flex-wrap: wrap; margin-top: 4px; }
.wd-skip { display: flex; align-items: center; justify-content: space-between; gap: 8px; flex-wrap: wrap; padding: 6px 8px; border-radius: var(--dcdr-radius-inner); background: var(--dcdr-hover); }
.wd-btn {
  flex: none; height: 30px; padding: 0 12px; border-radius: var(--dcdr-radius-inner);
  border: 1px solid var(--dcdr-border); background: var(--dcdr-surface-2);
  color: var(--dcdr-text-1); font-size: var(--dcdr-fs-xs); cursor: pointer;
}
.wd-btn:hover { border-color: var(--dcdr-accent-line); }
.wd-btn:disabled { opacity: .5; cursor: default; }
.wd-primary { border: none; background-image: var(--dcdr-accent-grad); color: var(--dcdr-text-inverse); font-weight: var(--dcdr-fw-semibold); }
.wd-danger { color: var(--dcdr-danger); border-color: var(--dcdr-danger); background: transparent; }
.wd-link { border: none; background: transparent; color: var(--dcdr-accent); font-size: var(--dcdr-fs-xs); cursor: pointer; padding: 0; }
.wd-hint { margin: 0; font-size: var(--dcdr-fs-xs); line-height: 1.6; color: var(--dcdr-text-2); }
.wd-error { margin: 0; font-size: var(--dcdr-fs-xs); line-height: 1.5; color: var(--dcdr-danger); }
.wd-foot { display: flex; justify-content: flex-end; padding-top: 4px; }
.wd-close:focus-visible, .wd-btn:focus-visible, .wd-link:focus-visible, .wd-file-btn:focus-visible,
.wd-input:focus-visible { outline: 2px solid var(--dcdr-accent-line); outline-offset: 1px; }
.mono { font-family: var(--dcdr-font-mono); }
@media (max-width: 700px) {
  .wd-main { grid-template-columns: 1fr; max-height: none; }
}
</style>
