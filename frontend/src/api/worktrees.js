import { api, unwrap } from './http'

// ===== V4.2 worktree-finish: Worktree 任务收尾 =====
// 会话级端点：先归属校验（越权/不存在 404），非 Worktree 会话 404；
// 功能开关 agent.workspace.git.enabled=false 时后端 503。

/** 收尾详情：状态/脏计数/提交数/改动数/cleanable/skipReason/canMerge/mergeBlockReason */
export const getWorktreeDetail = (sessionId) =>
  unwrap(api.get(`/api/sessions/${sessionId}/worktree`))

/** 相对基础分支的改动清单（committed + uncommitted + untracked） */
export const getWorktreeChanges = (sessionId) =>
  unwrap(api.get(`/api/sessions/${sessionId}/worktree/changes`))

/** 单文件 diff（复用 TextDiff 行结构，供 ArtifactDiff 渲染） */
export const getWorktreeDiff = (sessionId, path) =>
  unwrap(api.get(`/api/sessions/${sessionId}/worktree/diff`, { params: { path } }))

/** 提交 Worktree 改动（paths 为空/缺省=全部） */
export const commitWorktree = (sessionId, payload) =>
  unwrap(api.post(`/api/sessions/${sessionId}/worktree/commit`, payload))

/** 合并回基础分支（冲突/失败服务端自动 abort 并恢复父空间） */
export const mergeWorktree = (sessionId) =>
  unwrap(api.post(`/api/sessions/${sessionId}/worktree/merge`))

/** 清理/丢弃单任务；force=true 跳过安全判定（前端需二次确认） */
export const cleanupWorktree = (sessionId, force = false) =>
  unwrap(api.post(`/api/sessions/${sessionId}/worktree/cleanup`, { force: !!force }))

/** 批量清理候选（days 为空=全部；3/7/14/30/60 表示创建时间超过 N 天） */
export const getWorktreeCleanupCandidates = (workspaceId, days = null) =>
  unwrap(api.get(`/api/workspaces/${workspaceId}/worktrees/cleanup-candidates`,
    { params: days ? { days } : {} }))

/** 批量清理（只清理 cleanable 项，其余跳过并返回原因） */
export const cleanupWorktrees = (workspaceId, sessionIds) =>
  unwrap(api.post(`/api/workspaces/${workspaceId}/worktrees/cleanup`, { sessionIds }))
