/**
 * Worktree 任务纯函数（V4.2 worktree-task）：默认基础分支、分支名清理/预览、
 * 侧栏分组 key、徽标 tooltip。与组件解耦，便于 node --test 穷举。
 */

/** 默认 Base Branch：本地 main → master → 当前分支 → 第一个本地分支；无本地分支返回 '' */
export function defaultBaseBranch(branches) {
  const local = Array.isArray(branches?.local) ? branches.local : []
  if (!local.length) return ''
  if (local.includes('main')) return 'main'
  if (local.includes('master')) return 'master'
  const current = branches?.current
  if (current && local.includes(current) && !branches?.detached) return current
  return local[0]
}

/** 与后端同名规则：base 名里的 / \ 空白替换为 -、去首尾 -、截断 100；空则 base */
export function sanitizeBranchPart(baseName) {
  const s = String(baseName || '')
    .trim()
    .replace(/[\s/\\]+/g, '-')
    .replace(/^-+|-+$/g, '')
    .slice(0, 100)
  return s || 'base'
}

/** 后端 Hash 由服务端生成，这里只做展示预览（xxxxxxxx 占位） */
export function taskBranchPreview(baseName) {
  return `drwork/${sanitizeBranchPart(baseName)}-xxxxxxxx`
}

/** 侧栏分组 key：Worktree 会话归到父空间分组；普通会话用自身 workspaceId */
export function sessionGroupKey(session) {
  if (!session) return 'unbound'
  return session.worktree?.parentWorkspaceId || session.workspaceId || 'unbound'
}

/** 只读分支徽标的 hover 文案 */
export function worktreeBranchTitle(worktree) {
  if (!worktree) return ''
  const base = worktree.baseRemote
    ? `${worktree.baseRemote}/${worktree.baseBranch}`
    : worktree.baseBranch
  return `Worktree 任务 · 基于 ${base}${worktree.path ? ` · ${worktree.path}` : ''}`
}

/** 基础分支展示名（含远程前缀） */
export function baseBranchLabel(worktree) {
  if (!worktree) return ''
  return worktree.baseRemote ? `${worktree.baseRemote}/${worktree.baseBranch}` : worktree.baseBranch
}

// ===== V4.2 worktree-finish =====

const STATUS_LABEL = {
  active: '进行中',
  merged: '已合并',
  cleaned: '已清理'
}

/** Worktree 任务状态中文文案 */
export function worktreeStatusLabel(status) {
  return STATUS_LABEL[status] || status || STATUS_LABEL.active
}

export function isWorktreeCleaned(worktree) {
  return worktree?.status === 'cleaned'
}

export function isWorktreeMerged(worktree) {
  return worktree?.status === 'merged'
}

/** 创建新 Worktree 遇上限（后端 409 errorCode=WORKTREE_LIMIT） */
export function isWorktreeLimitError(e) {
  return e?.payload?.error === 'WORKTREE_LIMIT' || e?.error === 'WORKTREE_LIMIT'
}

/** 批量清理按时间范围：创建时间超过 N 天（与后端 days 语义一致） */
export const CLEANUP_SCOPE_DAYS = [3, 7, 14, 30, 60]

/** 候选列表默认勾选：只勾 cleanable 项（不安全项默认跳过） */
export function defaultCleanupSelection(items) {
  return (items || []).filter((i) => i && i.cleanable).map((i) => i.sessionId)
}

/** 批量清理结果摘要，如「已清理 2 个，跳过 1 个」 */
export function cleanupResultSummary(result) {
  const cleaned = Number(result?.cleaned) || 0
  const items = Array.isArray(result?.items) ? result.items : []
  const skipped = items.filter((i) => !i.cleaned).length
  if (!items.length) return `已清理 ${cleaned} 个`
  return `已清理 ${cleaned} 个，跳过 ${skipped} 个`
}
