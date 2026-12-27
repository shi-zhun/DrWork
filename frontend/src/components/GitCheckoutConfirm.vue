<template>
  <div class="cf">
    <div class="cf-target">
      目标分支：<b class="mono">{{ targetLabel }}</b>
      <span v-if="dirty" class="cf-dirty">未提交改动：{{ summary }}</span>
    </div>

    <div v-if="needLocalName" class="cf-field">
      <label class="cf-label" for="git-local-name">
        本地已有同名分支「{{ target.name }}」，请输入新的本地分支名
      </label>
      <input id="git-local-name" v-model="localName" class="cf-input mono" type="text"
             placeholder="例如：feature-xxx-2" autocomplete="off" />
    </div>

    <template v-if="dirty">
      <p class="cf-hint">切换前请选择如何处理当前未提交的改动：</p>
      <div class="cf-options" role="radiogroup" aria-label="未提交改动处理方式">
        <button v-for="opt in OPTIONS" :key="opt.value" type="button" role="radio"
                :aria-checked="strategy === opt.value" class="cf-opt"
                :class="{ active: strategy === opt.value, danger: opt.value === 'DISCARD' }"
                @click="pickStrategy(opt.value)">
          <span class="cf-opt-title">{{ opt.title }}</span>
          <span class="cf-opt-desc">{{ opt.desc }}</span>
        </button>
      </div>

      <template v-if="strategy === 'COMMIT'">
        <div class="cf-field">
          <label class="cf-label" for="git-commit-msg">提交信息</label>
          <input id="git-commit-msg" v-model="commitMessage" class="cf-input" type="text"
                 placeholder="例如：feat: 保存当前进度" autocomplete="off" />
        </div>
        <div class="cf-files-head">
          <span class="cf-label">要提交的文件（默认全选）</span>
          <button class="cf-link" type="button" @click="toggleAll">
            {{ allChecked ? '取消全选' : '全选' }}
          </button>
        </div>
        <div class="cf-files" role="group" aria-label="选择要提交的文件">
          <label v-for="c in changes" :key="c.path" class="cf-file">
            <input v-model="selectedPaths" type="checkbox" :value="c.path" />
            <span class="cf-tag">{{ changeLabel(c) }}</span>
            <span class="cf-path mono">{{ c.path }}</span>
          </label>
          <p v-if="!changes.length" class="cf-hint">没有可展示的变更文件</p>
          <p v-if="status.changesTruncated" class="cf-hint">
            变更过多，仅显示前 {{ changes.length }} 条；未勾选的改动会保留在工作区
          </p>
        </div>
      </template>

      <p v-if="strategy === 'STASH'" class="cf-hint">
        改动（含未跟踪文件）会存入 git stash，之后可在终端用 <span class="mono">git stash pop</span> 恢复。
      </p>
      <p v-if="strategy === 'DISCARD'" class="cf-danger">
        将丢弃已跟踪文件的未提交改动与未跟踪文件；被 .gitignore 忽略的文件不受影响。此操作不可恢复，需再次点击确认。
      </p>
    </template>

    <p v-if="error" class="cf-error" role="alert">{{ error }}</p>

    <div class="cf-actions">
      <button class="cf-btn" type="button" :disabled="busy" @click="$emit('cancel')">返回</button>
      <button class="cf-btn cf-primary" :class="{ 'cf-danger-btn': strategy === 'DISCARD' }"
              type="button" :disabled="busy" @click="submit">
        {{ submitLabel }}
      </button>
    </div>
  </div>
</template>

<script setup>
/**
 * 切换确认面板（嵌在 GitBranchSwitcher 弹窗内容区）：
 * - 脏工作区：三选一（默认提交到当前分支）+ 提交勾选面板 + 丢弃二次确认；
 * - 远程同名冲突：要求输入新的本地分支名（localName）。
 */
import { computed, ref, watch } from 'vue'
import {
  DEFAULT_DIRTY_STRATEGY,
  changeLabel,
  defaultCommitPaths,
  validateCommitMessage
} from '@/utils/gitBranch'

const OPTIONS = [
  { value: 'COMMIT', title: '提交到当前分支', desc: '最安全：先提交再切换' },
  { value: 'STASH', title: 'Stash 暂存', desc: '暂存改动（含未跟踪文件）后切换' },
  { value: 'DISCARD', title: '丢弃变更', desc: '放弃未提交改动后切换（不可恢复）' }
]

const props = defineProps({
  /** 当前空间 Git 状态（changes / counts 来自 status 接口） */
  status: { type: Object, required: true },
  /** { targetType, name, remote, needLocalName } */
  target: { type: Object, required: true },
  busy: { type: Boolean, default: false },
  serverError: { type: String, default: '' }
})

const emit = defineEmits(['cancel', 'confirm'])

const dirty = computed(() => props.status?.clean === false)
const changes = computed(() => props.status?.changes || [])
const summary = computed(() => {
  const s = props.status || {}
  const parts = []
  if (s.staged) parts.push(`暂存 ${s.staged}`)
  if (s.unstaged) parts.push(`修改 ${s.unstaged}`)
  if (s.untracked) parts.push(`未跟踪 ${s.untracked}`)
  if (s.conflicted) parts.push(`冲突 ${s.conflicted}`)
  return parts.join(' · ')
})
const targetLabel = computed(() => {
  const t = props.target
  if (t.targetType === 'remote') return `${t.remote}/${t.name}`
  return t.name
})
const needLocalName = computed(() => !!props.target?.needLocalName)

const strategy = ref(DEFAULT_DIRTY_STRATEGY)
const commitMessage = ref('')
const selectedPaths = ref(defaultCommitPaths(props.status))
const localName = ref('')
const discardArmed = ref(false)
const error = ref('')

const allChecked = computed(() =>
  changes.value.length > 0 && selectedPaths.value.length === changes.value.length
)
const submitLabel = computed(() => {
  if (props.busy) return '切换中…'
  if (dirty.value && strategy.value === 'DISCARD' && !discardArmed.value) return '丢弃变更并切换'
  if (dirty.value && strategy.value === 'DISCARD') return '再次点击确认丢弃'
  return '确认切换'
})

function pickStrategy(value) {
  strategy.value = value
  discardArmed.value = false
  error.value = ''
}

function toggleAll() {
  selectedPaths.value = allChecked.value ? [] : changes.value.map((c) => c.path)
}

function submit() {
  error.value = ''
  if (needLocalName.value && !localName.value.trim()) {
    error.value = '请填写新的本地分支名'
    return
  }
  let dirtyStrategy
  let message = ''
  let paths = []
  if (dirty.value) {
    dirtyStrategy = strategy.value
    if (dirtyStrategy === 'COMMIT') {
      const msgErr = validateCommitMessage(commitMessage.value)
      if (msgErr) {
        error.value = msgErr
        return
      }
      if (!selectedPaths.value.length) {
        error.value = '至少勾选一个要提交的文件'
        return
      }
      message = commitMessage.value.trim()
      paths = [...selectedPaths.value]
    }
    if (dirtyStrategy === 'DISCARD' && !discardArmed.value) {
      // 第一次点击只进入"确认态"，第二次点击才真正提交（WorkBuddy 的丢弃二次确认）
      discardArmed.value = true
      return
    }
  }
  emit('confirm', {
    dirtyStrategy,
    commitMessage: message,
    commitPaths: paths,
    localName: localName.value.trim()
  })
}

watch(() => props.serverError, (v) => {
  if (v) error.value = v
})
</script>

<style scoped>
.cf { display: flex; flex-direction: column; gap: 10px; min-height: 0; }
.cf-target { font-size: var(--dcdr-fs-sm); color: var(--dcdr-text-1); display: flex; flex-wrap: wrap; gap: 8px; align-items: center; }
.cf-dirty {
  padding: 1px 8px; border-radius: var(--dcdr-radius-pill);
  background: var(--dcdr-hover); color: var(--dcdr-warning); font-size: var(--dcdr-fs-2xs);
}
.cf-field { display: flex; flex-direction: column; gap: 6px; }
.cf-label { font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-2); }
.cf-input {
  height: 34px; padding: 0 10px; box-sizing: border-box; width: 100%;
  border: 1px solid var(--dcdr-border); border-radius: var(--dcdr-radius-inner);
  background: var(--dcdr-surface-2); color: var(--dcdr-text-1); font-size: var(--dcdr-fs-sm);
}
.cf-input:focus-visible { outline: 2px solid var(--dcdr-accent-line); outline-offset: 1px; }
.cf-hint { margin: 0; font-size: var(--dcdr-fs-xs); line-height: 1.6; color: var(--dcdr-text-2); }
.cf-options { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 8px; }
.cf-opt {
  display: flex; flex-direction: column; gap: 2px; padding: 8px 10px; text-align: left;
  border: 1px solid var(--dcdr-border); border-radius: var(--dcdr-radius-inner);
  background: var(--dcdr-surface-2); cursor: pointer; min-width: 0;
  transition: border-color var(--dcdr-dur) var(--dcdr-ease), background var(--dcdr-dur) var(--dcdr-ease);
}
.cf-opt:hover { border-color: var(--dcdr-accent-line); }
.cf-opt.active { border-color: var(--dcdr-accent); background: var(--dcdr-accent-wash); }
.cf-opt.danger.active { border-color: var(--dcdr-danger); background: var(--dcdr-hover); }
.cf-opt-title { font-size: var(--dcdr-fs-xs); font-weight: var(--dcdr-fw-semibold); color: var(--dcdr-text-1); }
.cf-opt-desc { font-size: var(--dcdr-fs-2xs); line-height: 1.4; color: var(--dcdr-text-3); }
.cf-files-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.cf-link {
  border: none; background: transparent; cursor: pointer; padding: 0;
  font-size: var(--dcdr-fs-xs); color: var(--dcdr-accent);
}
.cf-files {
  display: flex; flex-direction: column; gap: 4px; max-height: 180px; overflow: auto;
  padding: 8px; border: 1px solid var(--dcdr-border); border-radius: var(--dcdr-radius-inner);
  background: var(--dcdr-surface-faint);
}
.cf-file { display: flex; align-items: center; gap: 6px; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-1); cursor: pointer; }
.cf-tag {
  flex: none; padding: 0 6px; border-radius: var(--dcdr-radius-pill);
  background: var(--dcdr-hover); color: var(--dcdr-text-2); font-size: var(--dcdr-fs-2xs);
}
.cf-path { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; min-width: 0; }
.cf-danger { margin: 0; font-size: var(--dcdr-fs-xs); line-height: 1.6; color: var(--dcdr-danger); }
.cf-error { margin: 0; font-size: var(--dcdr-fs-xs); line-height: 1.5; color: var(--dcdr-danger); }
.cf-actions { display: flex; justify-content: flex-end; gap: 8px; margin-top: 4px; }
.cf-btn {
  height: 30px; padding: 0 14px; border-radius: var(--dcdr-radius-inner);
  border: 1px solid var(--dcdr-border); background: var(--dcdr-surface-2);
  color: var(--dcdr-text-1); font-size: var(--dcdr-fs-xs); cursor: pointer;
}
.cf-btn:hover { border-color: var(--dcdr-accent-line); }
.cf-btn:disabled { opacity: .55; cursor: default; }
.cf-primary {
  border: none; background-image: var(--dcdr-accent-grad); color: var(--dcdr-text-inverse);
  font-weight: var(--dcdr-fw-semibold);
}
.cf-primary.cf-danger-btn { background-image: none; background: var(--dcdr-danger); }
.cf-btn:focus-visible { outline: 2px solid var(--dcdr-accent-line); outline-offset: 1px; }
.mono { font-family: var(--dcdr-font-mono); }
@media (max-width: 640px) {
  .cf-options { grid-template-columns: 1fr; }
}
</style>
