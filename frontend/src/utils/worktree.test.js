import test from 'node:test'
import assert from 'node:assert/strict'
import {
  defaultBaseBranch,
  sanitizeBranchPart,
  taskBranchPreview,
  sessionGroupKey,
  worktreeBranchTitle,
  baseBranchLabel,
  worktreeStatusLabel,
  isWorktreeCleaned,
  isWorktreeMerged,
  isWorktreeLimitError,
  defaultCleanupSelection,
  cleanupResultSummary
} from './worktree.js'

test('defaultBaseBranch: main > master > 当前分支 > 第一个本地分支', () => {
  assert.equal(defaultBaseBranch({ local: ['develop', 'main', 'master'], current: 'develop' }), 'main')
  assert.equal(defaultBaseBranch({ local: ['develop', 'master'], current: 'develop' }), 'master')
  assert.equal(defaultBaseBranch({ local: ['develop', 'feat'], current: 'feat' }), 'feat')
  assert.equal(defaultBaseBranch({ local: ['develop', 'feat'], current: 'gone', detached: true }), 'develop')
  assert.equal(defaultBaseBranch({ local: [], remote: [] }), '')
  assert.equal(defaultBaseBranch(null), '')
})

test('sanitizeBranchPart 与 taskBranchPreview', () => {
  assert.equal(sanitizeBranchPart('feature/v4.2.0'), 'feature-v4.2.0')
  assert.equal(sanitizeBranchPart(' a / b\\c '), 'a-b-c')
  assert.equal(sanitizeBranchPart('///'), 'base')
  assert.equal(sanitizeBranchPart(null), 'base')
  assert.equal(taskBranchPreview('main'), 'drwork/main-xxxxxxxx')
  assert.equal(taskBranchPreview('feature/x'), 'drwork/feature-x-xxxxxxxx')
})

test('sessionGroupKey: worktree 会话归父空间，普通会话用 workspaceId', () => {
  assert.equal(
    sessionGroupKey({ workspaceId: 'ws_wt_1', worktree: { parentWorkspaceId: 'ws_parent' } }),
    'ws_parent'
  )
  assert.equal(sessionGroupKey({ workspaceId: 'ws_1' }), 'ws_1')
  assert.equal(sessionGroupKey({}), 'unbound')
  assert.equal(sessionGroupKey(null), 'unbound')
})

test('worktreeBranchTitle 与 baseBranchLabel', () => {
  const wt = { branch: 'drwork/main-abcd1234', baseType: 'remote', baseRemote: 'origin', baseBranch: 'develop', path: '/data/wt' }
  assert.equal(baseBranchLabel(wt), 'origin/develop')
  assert.equal(worktreeBranchTitle(wt), 'Worktree 任务 · 基于 origin/develop · /data/wt')
  assert.equal(baseBranchLabel({ baseBranch: 'main' }), 'main')
  assert.equal(worktreeBranchTitle(null), '')
})

test('worktreeStatusLabel 与状态判断', () => {
  assert.equal(worktreeStatusLabel('active'), '进行中')
  assert.equal(worktreeStatusLabel('merged'), '已合并')
  assert.equal(worktreeStatusLabel('cleaned'), '已清理')
  assert.equal(worktreeStatusLabel(undefined), '进行中')
  assert.equal(worktreeStatusLabel('unknown'), 'unknown')
  assert.equal(isWorktreeCleaned({ status: 'cleaned' }), true)
  assert.equal(isWorktreeCleaned({ status: 'active' }), false)
  assert.equal(isWorktreeCleaned(null), false)
  assert.equal(isWorktreeMerged({ status: 'merged' }), true)
  assert.equal(isWorktreeMerged({ status: 'active' }), false)
})

test('isWorktreeLimitError 识别后端 WORKTREE_LIMIT', () => {
  assert.equal(isWorktreeLimitError({ payload: { code: 409, error: 'WORKTREE_LIMIT' } }), true)
  assert.equal(isWorktreeLimitError({ error: 'WORKTREE_LIMIT' }), true)
  assert.equal(isWorktreeLimitError({ payload: { code: 409, error: 'OTHER' } }), false)
  assert.equal(isWorktreeLimitError(new Error('x')), false)
  assert.equal(isWorktreeLimitError(null), false)
})

test('defaultCleanupSelection 只勾选 cleanable 项', () => {
  const items = [
    { sessionId: 'a', cleanable: true },
    { sessionId: 'b', cleanable: false, skipReason: '有未提交改动' },
    { sessionId: 'c', cleanable: true }
  ]
  assert.deepEqual(defaultCleanupSelection(items), ['a', 'c'])
  assert.deepEqual(defaultCleanupSelection(null), [])
})

test('cleanupResultSummary 汇总清理与跳过数量', () => {
  assert.equal(cleanupResultSummary({ cleaned: 2, items: [
    { cleaned: true }, { cleaned: true }, { cleaned: false }
  ] }), '已清理 2 个，跳过 1 个')
  assert.equal(cleanupResultSummary({ cleaned: 1, items: [{ cleaned: true }] }), '已清理 1 个，跳过 0 个')
  assert.equal(cleanupResultSummary({ cleaned: 0, items: [] }), '已清理 0 个')
  assert.equal(cleanupResultSummary(null), '已清理 0 个')
})
