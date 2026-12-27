/**
 * 空间 Git 分支纯函数：徽标文案、脏计数、分支过滤、状态码标签、切换请求组装。
 * 与组件解耦，便于 node --test 穷举；后端只回事实字段。
 */

export const DEFAULT_DIRTY_STRATEGY = 'COMMIT'

const STRATEGY_LABEL = {
  COMMIT: '提交到当前分支',
  STASH: 'Stash 暂存',
  DISCARD: '丢弃变更',
  NONE: '直接切换'
}

const CODE_LABEL = {
  A: '新增',
  M: '修改',
  D: '删除',
  R: '重命名',
  C: '复制',
  U: '冲突',
  '?': '未跟踪'
}

/** 徽标上的分支文案；detached 时用短 commit 兜底 */
export function branchLabel(status) {
  if (!status || !status.gitRepo) return ''
  if (status.detached) return status.head ? `detached@${status.head}` : 'detached'
  return status.branch || '未知分支'
}

/** 是否有未提交改动（徽标脏点、切换前确认） */
export function isDirty(status) {
  if (!status || !status.gitRepo) return false
  return status.clean === false
}

/** 脏计数汇总（徽标 tooltip / 确认弹窗展示） */
export function dirtyCounts(status) {
  const staged = Number(status?.staged) || 0
  const unstaged = Number(status?.unstaged) || 0
  const untracked = Number(status?.untracked) || 0
  const conflicted = Number(status?.conflicted) || 0
  return { staged, unstaged, untracked, conflicted, total: staged + unstaged + untracked + conflicted }
}

/** 脏状态摘要文案，如「暂存 1 · 修改 2 · 未跟踪 1」；干净返回空串 */
export function dirtySummary(status) {
  const c = dirtyCounts(status)
  const parts = []
  if (c.staged) parts.push(`暂存 ${c.staged}`)
  if (c.unstaged) parts.push(`修改 ${c.unstaged}`)
  if (c.untracked) parts.push(`未跟踪 ${c.untracked}`)
  if (c.conflicted) parts.push(`冲突 ${c.conflicted}`)
  return parts.join(' · ')
}

/** 单条变更的中文标签：优先取暂存区状态码，其次工作区，未跟踪特判 */
export function changeLabel(change) {
  if (!change) return '改动'
  if (change.indexStatus === '?' && change.workTreeStatus === '?') return '未跟踪'
  const code = change.indexStatus && change.indexStatus !== ' ' && change.indexStatus !== '?'
    ? change.indexStatus
    : change.workTreeStatus
  return CODE_LABEL[code] || code || '改动'
}

/** 按关键字过滤本地/远程分支（大小写不敏感）；不匹配时返回空数组 */
export function filterBranches(branches, keyword) {
  const local = Array.isArray(branches?.local) ? branches.local : []
  const remote = Array.isArray(branches?.remote) ? branches.remote : []
  const kw = String(keyword || '').trim().toLowerCase()
  if (!kw) return { local, remote }
  return {
    local: local.filter((name) => String(name).toLowerCase().includes(kw)),
    remote: remote.filter((b) => String(b?.fullName || '').toLowerCase().includes(kw)
      || String(b?.name || '').toLowerCase().includes(kw))
  }
}

/** 选择的远程分支短名是否与本地分支同名（WorkBuddy 口径：提示手动命名） */
export function hasLocalNameConflict(branches, remoteName) {
  return (branches?.local || []).includes(remoteName)
}

/** 提交面板默认勾选全部变更路径 */
export function defaultCommitPaths(status) {
  return (status?.changes || []).map((c) => c.path)
}

export function strategyLabel(strategy) {
  return STRATEGY_LABEL[strategy] || strategy || STRATEGY_LABEL.NONE
}

/** 提交信息校验：返回空串表示通过，否则返回给用户看的提示 */
export function validateCommitMessage(message) {
  return String(message || '').trim() ? '' : '请填写提交信息'
}

/** 新建分支/初始分支名校验（后端仍用 git check-ref-format 兜底）：返回空串表示通过 */
export function validateBranchDraft(name) {
  const s = String(name || '').trim()
  if (!s) return '请输入分支名'
  if (s.startsWith('-')) return '分支名不能以 - 开头'
  if (/\s/.test(s)) return '分支名不能包含空格'
  if (s.includes('..') || s.includes('~') || s.includes('^') || s.includes(':')) {
    return '分支名包含不支持的字符'
  }
  return ''
}

/**
 * 组装 checkout 请求体：只带当前策略需要的字段，避免把无关字段（或空串）发给后端。
 * @param {object} input { targetType, name, remote, localName, dirtyStrategy, commitMessage, commitPaths }
 */
export function buildCheckoutPayload(input) {
  const targetType = input.targetType === 'remote' ? 'remote' : 'local'
  const payload = { targetType, name: String(input.name || '').trim() }
  if (targetType === 'remote') {
    payload.remote = input.remote
    const localName = String(input.localName || '').trim()
    if (localName) payload.localName = localName
  }
  if (!input.dirtyStrategy) return payload
  payload.dirtyStrategy = input.dirtyStrategy
  if (input.dirtyStrategy === 'COMMIT') {
    payload.commitMessage = String(input.commitMessage || '').trim()
    if (Array.isArray(input.commitPaths) && input.commitPaths.length) {
      payload.commitPaths = [...input.commitPaths]
    }
  }
  return payload
}
