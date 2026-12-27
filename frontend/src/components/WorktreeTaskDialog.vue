<template>
  <div v-if="visible" class="wt-mask" @click.self="close">
    <div class="wt-dialog" role="dialog" aria-modal="true" aria-label="新建工作会话">
      <div class="wt-head">
        <h3>新建工作会话</h3>
        <button class="wt-close" type="button" aria-label="关闭" :disabled="submitting" @click="close">×</button>
      </div>
      <div class="wt-sub">
        <span>空间：<b>{{ workspace?.name || '' }}</b></span>
        <!-- WorkBuddy 口径：创建任务时即可看到当前分支并切换（仅真实 Git 仓库显示） -->
        <GitBranchBadge v-if="gitRepo" :workspace-id="workspace.id"
                        :git-available="workspace.gitAvailable !== false" />
      </div>

      <p v-if="!checkingGit && !gitRepo" class="wt-hint">
        该空间不是 Git 仓库或未开启分支能力，将创建普通工作会话。
      </p>
      <label v-if="gitRepo" class="wt-toggle">
        <input v-model="useWorktree" type="checkbox" :disabled="submitting" />
        <span class="wt-toggle-text">
          <span class="wt-toggle-title">使用 Worktree 隔离</span>
          <span class="wt-toggle-desc">基于基础分支新建独立工作目录与任务分支，不污染当前工作区（默认关闭）</span>
        </span>
      </label>

      <template v-if="useWorktree">
        <div class="wt-field">
          <span class="wt-label" id="wt-base-label">基础分支（Base Branch）</span>
          <div class="wt-base-row">
            <el-select v-model="baseKey" class="wt-select" filterable :disabled="submitting || loading || emptyRepo"
                       placeholder="选择基础分支" aria-labelledby="wt-base-label">
              <el-option-group v-if="localOptions.length" label="本地分支">
                <el-option v-for="o in localOptions" :key="o.value" :label="o.label" :value="o.value" />
              </el-option-group>
              <el-option-group v-if="remoteOptions.length" label="远程分支">
                <el-option v-for="o in remoteOptions" :key="o.value" :label="o.label" :value="o.value" />
              </el-option-group>
            </el-select>
            <button class="wt-btn" type="button" :disabled="submitting || loading || refreshing"
                    @click="refreshBranches">
              {{ refreshing ? '刷新中…' : '刷新远端' }}
            </button>
          </div>
          <p v-if="loading" class="wt-hint">加载分支中…</p>
          <p v-if="fetchError" class="wt-warn" role="status">{{ fetchError }}</p>
          <p v-if="loadError" class="wt-error" role="alert">{{ loadError }}</p>
          <p v-if="emptyRepo" class="wt-warn">该仓库还没有提交或分支，无法创建 Worktree。</p>
          <p v-else-if="baseName" class="wt-hint">
            将创建任务分支：<span class="mono">{{ branchPreview }}</span>。
            基于所选基础分支的最新提交，当前未提交改动不会带入；创建后基础分支与任务分支锁定。
          </p>
        </div>
      </template>

      <p v-if="errorMsg" class="wt-error" role="alert">{{ errorMsg }}</p>
      <div v-if="limitHit" class="wt-limit">
        <span class="wt-warn">请先清理该空间的 Worktree 任务后再创建。</span>
        <button class="wt-btn" type="button" :disabled="submitting" @click="$emit('open-cleanup', workspace)">
          清理 Worktree…
        </button>
      </div>
      <p v-if="submitting" class="wt-hint" role="status">正在创建 Worktree… 大型仓库可能需要数十秒，请勿关闭。</p>

      <div class="wt-actions">
        <button class="wt-btn" type="button" :disabled="submitting" @click="close">取消</button>
        <button class="wt-btn wt-primary" type="button" :disabled="submitDisabled" @click="submit">
          {{ submitLabel }}
        </button>
      </div>
    </div>
  </div>
</template>

<script setup>
/**
 * 新建工作会话弹窗（V4.2 worktree-task，WorkBuddy 口径）：
 * - 「使用 Worktree 隔离」默认关闭；关闭时点确认走现有普通建会话（emit ordinary）；
 * - 开启后选择 Base Branch（默认本地主分支 main→master→当前分支→第一个本地），
 *   支持 el-select 搜索与刷新远端（fetch 失败只提示不阻断）；
 * - 确认后调用 createWorktreeSession，创建中禁用并显示进度，失败内联展示后端文案。
 */
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { createWorktreeSession, getGitBranches, getGitStatus } from '@/api/workspaces'
import { extractMessage } from '@/api/http'
import GitBranchBadge from '@/components/GitBranchBadge.vue'
import { defaultBaseBranch, isWorktreeLimitError, taskBranchPreview } from '@/utils/worktree'

const props = defineProps({
  visible: { type: Boolean, default: false },
  workspace: { type: Object, default: null },
  model: { type: String, default: '' }
})
const emit = defineEmits(['update:visible', 'created', 'ordinary', 'open-cleanup'])

const useWorktree = ref(false)
const limitHit = ref(false)
/** 当前空间是否是真 Git 仓库（非 Git 不显示 Worktree 开关与分支徽标） */
const gitRepo = ref(false)
const checkingGit = ref(false)
const branches = ref(null)
const loading = ref(false)
const refreshing = ref(false)
const loadError = ref('')
const fetchError = ref('')
const baseKey = ref('')
const submitting = ref(false)
const errorMsg = ref('')

const localOptions = computed(() =>
  (branches.value?.local || []).map((name) => ({ label: name, value: `local|${name}` }))
)
const remoteOptions = computed(() =>
  (branches.value?.remote || []).map((b) => ({
    label: b.fullName,
    value: `remote|${b.remote}|${b.name}`
  }))
)
const emptyRepo = computed(() =>
  !loading.value && !!branches.value && !localOptions.value.length && !remoteOptions.value.length
)
const selected = computed(() => {
  const raw = baseKey.value || ''
  const parts = raw.split('|')
  if (parts[0] === 'local') return { baseType: 'local', baseName: parts[1] || '', baseRemote: null }
  if (parts[0] === 'remote') return { baseType: 'remote', baseRemote: parts[1] || '', baseName: parts[2] || '' }
  return { baseType: 'local', baseName: '', baseRemote: null }
})
const baseName = computed(() => selected.value.baseName)
const branchPreview = computed(() => taskBranchPreview(baseName.value))
const submitDisabled = computed(() =>
  submitting.value || loading.value || (useWorktree.value && (emptyRepo.value || !baseName.value))
)
const submitLabel = computed(() => (submitting.value ? '正在创建 Worktree…' : '创建'))

function close() {
  if (submitting.value) return
  emit('update:visible', false)
}

function pickDefault() {
  const list = branches.value
  if (!list) return
  const local = defaultBaseBranch(list)
  if (local) {
    baseKey.value = `local|${local}`
    return
  }
  const remote = (list.remote || [])[0]
  if (remote) baseKey.value = `remote|${remote.remote}|${remote.name}`
  else baseKey.value = ''
}

async function checkGitRepo() {
  if (!props.workspace?.id) {
    gitRepo.value = false
    return
  }
  checkingGit.value = true
  try {
    const st = await getGitStatus(props.workspace.id)
    gitRepo.value = !!st?.gitRepo
  } catch {
    gitRepo.value = false
  } finally {
    checkingGit.value = false
  }
  if (gitRepo.value) await loadBranches(false)
}

async function loadBranches(refresh = false) {
  if (!props.workspace?.id) return
  if (refresh) {
    refreshing.value = true
    fetchError.value = ''
  } else {
    loading.value = true
    loadError.value = ''
  }
  try {
    const res = await getGitBranches(props.workspace.id, refresh)
    branches.value = res || { local: [], remote: [] }
    if (refresh && res?.fetchError) fetchError.value = res.fetchError
    // 刷新远端后若当前选中的基础分支仍存在就保留，避免用户刚选的被重置回默认
    const stillThere = localOptions.value.some((o) => o.value === baseKey.value)
      || remoteOptions.value.some((o) => o.value === baseKey.value)
    if (!baseKey.value || !stillThere) pickDefault()
  } catch (e) {
    const msg = extractMessage(e) || '加载分支失败'
    if (refresh) fetchError.value = msg
    else loadError.value = msg
  } finally {
    loading.value = false
    refreshing.value = false
  }
}

async function refreshBranches() {
  await loadBranches(true)
}

async function submit() {
  if (submitDisabled.value) return
  errorMsg.value = ''
  limitHit.value = false
  if (!useWorktree.value) {
    emit('ordinary', props.workspace)
    emit('update:visible', false)
    return
  }
  submitting.value = true
  try {
    const sel = selected.value
    const session = await createWorktreeSession(props.workspace.id, {
      baseType: sel.baseType,
      baseName: sel.baseName,
      ...(sel.baseType === 'remote' ? { baseRemote: sel.baseRemote } : {}),
      ...(props.model ? { model: props.model } : {})
    })
    ElMessage.success(`已创建 Worktree 任务：${session?.worktree?.branch || ''}`)
    emit('created', session)
    emit('update:visible', false)
  } catch (e) {
    errorMsg.value = extractMessage(e) || '创建 Worktree 失败'
    limitHit.value = isWorktreeLimitError(e)
  } finally {
    submitting.value = false
  }
}

watch(() => props.visible, (v) => {
  if (!v) return
  useWorktree.value = false
  branches.value = null
  baseKey.value = ''
  fetchError.value = ''
  loadError.value = ''
  errorMsg.value = ''
  limitHit.value = false
  gitRepo.value = false
  branches.value = null
  checkGitRepo()
})

watch(useWorktree, (v) => {
  errorMsg.value = ''
  if (v && gitRepo.value && !branches.value) loadBranches(false)
})
</script>

<style scoped>
.wt-mask {
  position: fixed; inset: 0; background: var(--dcdr-mask);
  display: flex; align-items: center; justify-content: center; z-index: var(--dcdr-z-modal);
}
.wt-dialog {
  width: min(520px, 92vw); max-height: 85vh; overflow: auto; box-sizing: border-box;
  background: var(--dcdr-surface); border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-card); box-shadow: var(--dcdr-shadow-pop); padding: 18px 20px;
}
.wt-head { display: flex; align-items: center; justify-content: space-between; }
.wt-head h3 { margin: 0; font-size: var(--dcdr-fs-md); color: var(--dcdr-text-1); }
.wt-close {
  border: none; background: transparent; font-size: var(--dcdr-fs-xl); cursor: pointer;
  color: var(--dcdr-text-3); line-height: 1;
}
.wt-close:hover { color: var(--dcdr-text-1); }
.wt-close:disabled { opacity: .5; cursor: default; }
.wt-sub {
  margin: 6px 0 12px; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-2);
  display: flex; align-items: center; gap: 8px; flex-wrap: wrap;
}
.wt-toggle {
  display: flex; align-items: flex-start; gap: 8px; padding: 10px;
  border: 1px solid var(--dcdr-border); border-radius: var(--dcdr-radius-inner);
  background: var(--dcdr-surface-2); cursor: pointer;
}
.wt-toggle input { margin-top: 2px; accent-color: var(--dcdr-accent); }
.wt-toggle-text { display: flex; flex-direction: column; gap: 2px; min-width: 0; }
.wt-toggle-title { font-size: var(--dcdr-fs-sm); font-weight: var(--dcdr-fw-semibold); color: var(--dcdr-text-1); }
.wt-toggle-desc { font-size: var(--dcdr-fs-2xs); line-height: 1.5; color: var(--dcdr-text-3); }
.wt-field { margin-top: 12px; display: flex; flex-direction: column; gap: 6px; }
.wt-label { font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-2); }
.wt-base-row { display: flex; gap: 8px; align-items: center; }
.wt-select { flex: 1; min-width: 0; }
.wt-btn {
  flex: none; height: 32px; padding: 0 12px; border-radius: var(--dcdr-radius-inner);
  border: 1px solid var(--dcdr-border); background: var(--dcdr-surface-2);
  color: var(--dcdr-text-1); font-size: var(--dcdr-fs-xs); cursor: pointer;
}
.wt-btn:hover { border-color: var(--dcdr-accent-line); }
.wt-btn:disabled { opacity: .55; cursor: default; }
.wt-btn:focus-visible, .wt-close:focus-visible { outline: 2px solid var(--dcdr-accent-line); outline-offset: 1px; }
.wt-primary {
  border: none; background-image: var(--dcdr-accent-grad); color: var(--dcdr-text-inverse);
  font-weight: var(--dcdr-fw-semibold);
}
.wt-hint { margin: 0; font-size: var(--dcdr-fs-xs); line-height: 1.6; color: var(--dcdr-text-2); }
.wt-warn { margin: 0; font-size: var(--dcdr-fs-xs); line-height: 1.5; color: var(--dcdr-warning); }
.wt-error { margin: 8px 0 0; font-size: var(--dcdr-fs-xs); line-height: 1.5; color: var(--dcdr-danger); }
.wt-limit { display: flex; align-items: center; justify-content: space-between; gap: 8px; flex-wrap: wrap; margin-top: 8px; }
.wt-actions { display: flex; justify-content: flex-end; gap: 8px; margin-top: 16px; }
.mono { font-family: var(--dcdr-font-mono); }
</style>
