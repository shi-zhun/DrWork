import test from 'node:test'
import assert from 'node:assert/strict'
import {
  branchLabel,
  isDirty,
  dirtyCounts,
  dirtySummary,
  changeLabel,
  filterBranches,
  hasLocalNameConflict,
  defaultCommitPaths,
  strategyLabel,
  validateCommitMessage,
  validateBranchDraft,
  buildCheckoutPayload
} from './gitBranch.js'

test('branchLabel: 普通分支 / detached / 非 Git 空间', () => {
  assert.equal(branchLabel({ gitRepo: true, branch: 'feature/x', detached: false }), 'feature/x')
  assert.equal(branchLabel({ gitRepo: true, branch: null, detached: true, head: '95d67ba' }), 'detached@95d67ba')
  assert.equal(branchLabel({ gitRepo: true, branch: null, detached: true, head: null }), 'detached')
  assert.equal(branchLabel({ gitRepo: false, branch: 'main' }), '')
  assert.equal(branchLabel(null), '')
})

test('isDirty 与 dirtyCounts/dirtySummary', () => {
  const dirty = { gitRepo: true, clean: false, staged: 1, unstaged: 2, untracked: 1, conflicted: 0 }
  assert.equal(isDirty(dirty), true)
  assert.equal(isDirty({ gitRepo: true, clean: true }), false)
  assert.equal(isDirty({ gitRepo: false, clean: false }), false)
  assert.equal(isDirty(null), false)
  assert.deepEqual(dirtyCounts(dirty), { staged: 1, unstaged: 2, untracked: 1, conflicted: 0, total: 4 })
  assert.equal(dirtySummary(dirty), '暂存 1 · 修改 2 · 未跟踪 1')
  assert.equal(dirtySummary({ clean: true }), '')
  assert.equal(dirtySummary({ conflicted: 1 }), '冲突 1')
})

test('changeLabel: 未跟踪特判与状态码优先级', () => {
  assert.equal(changeLabel({ indexStatus: '?', workTreeStatus: '?' }), '未跟踪')
  assert.equal(changeLabel({ indexStatus: 'M', workTreeStatus: ' ' }), '修改')
  assert.equal(changeLabel({ indexStatus: ' ', workTreeStatus: 'D' }), '删除')
  assert.equal(changeLabel({ indexStatus: 'R', workTreeStatus: 'M' }), '重命名')
  assert.equal(changeLabel({ indexStatus: 'A', workTreeStatus: ' ' }), '新增')
  assert.equal(changeLabel({ indexStatus: 'X', workTreeStatus: ' ' }), 'X')
  assert.equal(changeLabel(null), '改动')
})

test('filterBranches: 关键字过滤本地与远程（匹配远程全名或短名）', () => {
  const branches = {
    local: ['main', 'feature/auth', 'develop'],
    remote: [
      { fullName: 'origin/feature/omp', remote: 'origin', name: 'feature/omp' },
      { fullName: 'origin/main', remote: 'origin', name: 'main' }
    ]
  }
  assert.deepEqual(filterBranches(branches, '').local, branches.local)
  const auth = filterBranches(branches, 'AUTH')
  assert.deepEqual(auth.local, ['feature/auth'])
  assert.equal(auth.remote.length, 0)
  const main = filterBranches(branches, 'origin/main')
  assert.equal(main.remote.length, 1)
  assert.equal(main.remote[0].name, 'main')
  assert.deepEqual(filterBranches(null, 'x'), { local: [], remote: [] })
})

test('hasLocalNameConflict 与 defaultCommitPaths', () => {
  const branches = { local: ['main', 'develop'], remote: [] }
  assert.equal(hasLocalNameConflict(branches, 'develop'), true)
  assert.equal(hasLocalNameConflict(branches, 'feature'), false)
  assert.deepEqual(defaultCommitPaths({ changes: [{ path: 'a' }, { path: 'b' }] }), ['a', 'b'])
  assert.deepEqual(defaultCommitPaths(null), [])
})

test('strategyLabel 与 validateCommitMessage', () => {
  assert.equal(strategyLabel('COMMIT'), '提交到当前分支')
  assert.equal(strategyLabel('STASH'), 'Stash 暂存')
  assert.equal(strategyLabel('DISCARD'), '丢弃变更')
  assert.equal(strategyLabel(null), '直接切换')
  assert.equal(validateCommitMessage('  '), '请填写提交信息')
  assert.equal(validateCommitMessage('wip'), '')
})

test('validateBranchDraft: 空 / 非法字符 / 合法分支名', () => {
  assert.equal(validateBranchDraft(''), '请输入分支名')
  assert.equal(validateBranchDraft('   '), '请输入分支名')
  assert.match(validateBranchDraft('-bad'), /- 开头/)
  assert.match(validateBranchDraft('feature bad'), /空格/)
  assert.match(validateBranchDraft('a..b'), /不支持的字符/)
  assert.equal(validateBranchDraft('feature/选择分支'), '')
  assert.equal(validateBranchDraft('main'), '')
})

test('buildCheckoutPayload: 本地/远程与三种策略字段裁剪', () => {
  assert.deepEqual(
    buildCheckoutPayload({ targetType: 'local', name: ' feature ', remote: 'origin', localName: 'x' }),
    { targetType: 'local', name: 'feature' }
  )
  assert.deepEqual(
    buildCheckoutPayload({ targetType: 'remote', name: 'develop', remote: 'origin', localName: ' develop-2 ', dirtyStrategy: 'STASH' }),
    { targetType: 'remote', name: 'develop', remote: 'origin', localName: 'develop-2', dirtyStrategy: 'STASH' }
  )
  assert.deepEqual(
    buildCheckoutPayload({
      targetType: 'local', name: 'main', dirtyStrategy: 'COMMIT', commitMessage: ' wip ', commitPaths: ['a.txt']
    }),
    { targetType: 'local', name: 'main', dirtyStrategy: 'COMMIT', commitMessage: 'wip', commitPaths: ['a.txt'] }
  )
  // 全量提交不带 commitPaths；非提交策略不带消息/路径
  assert.deepEqual(
    buildCheckoutPayload({ targetType: 'local', name: 'main', dirtyStrategy: 'COMMIT', commitMessage: 'wip', commitPaths: [] }),
    { targetType: 'local', name: 'main', dirtyStrategy: 'COMMIT', commitMessage: 'wip' }
  )
  assert.deepEqual(
    buildCheckoutPayload({ targetType: 'local', name: 'main', dirtyStrategy: 'DISCARD', commitMessage: 'x', commitPaths: ['a'] }),
    { targetType: 'local', name: 'main', dirtyStrategy: 'DISCARD' }
  )
})
