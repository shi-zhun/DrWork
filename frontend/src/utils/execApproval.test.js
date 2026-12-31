import test from 'node:test'
import assert from 'node:assert/strict'
import { groupApprovalDockCards, pendingApprovalsOf, resolveApprovalDockItems } from './execApproval.js'

const pending = (payload) => '[[EXEC-APPROVAL-NEEDED]]' + JSON.stringify(payload) + '\n等用户确认'

test('workspace_exec 与 skill_run 的待确认结果都能推导出审批卡片', () => {
  const msg = {
    toolInvocations: [
      { name: 'workspace_exec', result: pending({ command: 'npm run build', hash: 'h1', cwd: '/w', timeoutSeconds: 60 }) },
      { name: 'skill_run', result: pending({ command: 'python -I -B x/__runner__.py', hash: 'h2', cwd: '/w', timeoutSeconds: 60, skill: 's', script: 'scripts/run.py', args: ['a'], scriptPreview: 'print(1)' }) },
      { name: 'calculator', result: pending({ command: 'x', hash: 'h3', cwd: '/w', timeoutSeconds: 60 }) }
    ]
  }
  const out = pendingApprovalsOf(msg)
  assert.equal(out.length, 2)
  assert.equal(out[0].command, 'npm run build')
  assert.equal(out[1].skill, 's')
  assert.equal(out[1].script, 'scripts/run.py')
  assert.deepEqual(out[1].args, ['a'])
})

test('解析失败或非待确认结果不产出卡片', () => {
  assert.deepEqual(pendingApprovalsOf({ toolInvocations: [{ name: 'skill_run', result: '正常结果' }] }), [])
  assert.deepEqual(pendingApprovalsOf({ toolInvocations: [{ name: 'skill_run', result: '[[EXEC-APPROVAL-NEEDED]]{bad json' }] }), [])
})

test('hash 缺失或为空（空串/null）的负载被丢弃', () => {
  const withHash = (hash) => pending({ command: 'ls', hash, cwd: '/w' })
  const out = pendingApprovalsOf({
    toolInvocations: [
      { name: 'workspace_exec', result: withHash('') },
      { name: 'workspace_exec', result: withHash(null) },
      { name: 'workspace_exec', result: '[[EXEC-APPROVAL-NEEDED]]{"command":"ls"}' },
      { name: 'workspace_exec', result: withHash('h-ok') }
    ]
  })
  assert.deepEqual(out, [{ command: 'ls', hash: 'h-ok', cwd: '/w' }])
})

test('item.name 为空串或缺失时走兼容分支解析 result，非审批工具名仍跳过', () => {
  const result = pending({ command: 'pwd', hash: 'h-compat' })
  const out = pendingApprovalsOf({
    toolInvocations: [
      { name: '', result },
      { result },
      { name: null, result },
      { name: 'bash', result },
      null
    ]
  })
  assert.equal(out.length, 3)
  assert.ok(out.every((p) => p.hash === 'h-compat'))
})

test('toolInvocations 非数组、空数组或消息为空时返回 []', () => {
  assert.deepEqual(pendingApprovalsOf(null), [])
  assert.deepEqual(pendingApprovalsOf(undefined), [])
  assert.deepEqual(pendingApprovalsOf({}), [])
  assert.deepEqual(pendingApprovalsOf({ toolInvocations: [] }), [])
  assert.deepEqual(pendingApprovalsOf({ toolInvocations: 'not-array' }), [])
  assert.deepEqual(pendingApprovalsOf({ toolInvocations: {} }), [])
})

test('result 非字符串（null/对象/数字）不报错且不产出卡片', () => {
  assert.doesNotThrow(() => pendingApprovalsOf({
    toolInvocations: [
      { name: 'skill_run', result: null },
      { name: 'skill_run', result: { hash: 'h' } },
      { name: 'skill_run', result: 123 },
      { name: 'skill_run', result: true }
    ]
  }))
  assert.deepEqual(pendingApprovalsOf({
    toolInvocations: [{ name: 'skill_run', result: { hash: 'h' } }]
  }), [])
})

test('首行合法 JSON 后带多行文本只取首行，多行 JSON 不拼接解析', () => {
  const payload = { command: 'echo hi', hash: 'h-multi', cwd: '/w' }
  const out = pendingApprovalsOf({ toolInvocations: [{ name: 'skill_run', result: pending(payload) + '\n第二行说明\n第三行' }] })
  assert.deepEqual(out, [payload])
  assert.deepEqual(pendingApprovalsOf({
    toolInvocations: [{ name: 'skill_run', result: '[[EXEC-APPROVAL-NEEDED]]{\n  "command": "x",\n  "hash": "h2"\n}' }]
  }), [])
})

test('resolveApprovalDockItems: 流式审批只显示当前会话的审批轮', () => {
  const round = [{ hash: 'h1', command: 'ls' }]
  const pending = [{ id: 1, hash: 'h0', command: 'pwd' }]
  assert.deepEqual(resolveApprovalDockItems({
    streaming: true, approvalRound: round, streamSessionId: 's1', currentSessionId: 's1',
    approvalMode: 'resume', pendingApprovals: pending, rows: []
  }), round)
  assert.deepEqual(resolveApprovalDockItems({
    streaming: true, approvalRound: round, streamSessionId: 's2', currentSessionId: 's1',
    approvalMode: 'resume', pendingApprovals: pending, rows: []
  }), [])
})

test('resolveApprovalDockItems: resume 形态优先取后端挂起列表，处理完不回退到消息', () => {
  const pending = [{ id: 1, hash: 'h0', command: 'pwd' }]
  const oldRow = { type: 'approval', approvals: [{ id: 1, hash: 'h0', command: 'pwd' }] }
  assert.deepEqual(resolveApprovalDockItems({
    streaming: false, approvalMode: 'resume', pendingApprovals: pending, rows: [oldRow]
  }), pending)
  assert.deepEqual(resolveApprovalDockItems({
    streaming: false, approvalMode: 'resume', pendingApprovals: [], rows: [oldRow]
  }), [])
})

test('resolveApprovalDockItems: inline 形态退回最后一条待审批消息', () => {
  const first = [{ hash: 'h1', command: 'first' }]
  const last = [{ hash: 'h2', command: 'last' }]
  const rows = [{ type: 'msg' }, { type: 'approval', approvals: first }, { type: 'msg' }, { type: 'approval', approvals: last }]
  assert.deepEqual(resolveApprovalDockItems({
    streaming: false, approvalMode: 'inline', pendingApprovals: [], rows
  }), last)
  assert.deepEqual(resolveApprovalDockItems({
    streaming: false, approvalMode: 'inline', pendingApprovals: [], rows: [{ type: 'msg' }, { type: 'approval', approvals: [] }]
  }), [])
})

test('resolveApprovalDockItems: 非流式优先后端挂起列表，流式审批为 null 时不显示', () => {
  const pending = [{ id: 2, hash: 'h2', command: 'git status' }]
  assert.deepEqual(resolveApprovalDockItems({
    streaming: false, approvalMode: 'inline', pendingApprovals: pending,
    rows: [{ type: 'approval', approvals: [{ hash: 'h1' }] }]
  }), pending)
  assert.deepEqual(resolveApprovalDockItems({
    streaming: true, approvalRound: null, streamSessionId: 's1', currentSessionId: 's1'
  }), [])
})

test('groupApprovalDockCards: resume 每条命令一张卡，inline 同批合一张', () => {
  const a = { id: 1, hash: 'h1', command: 'a' }
  const b = { id: 2, hash: 'h2', command: 'b' }
  assert.deepEqual(groupApprovalDockCards([a, b], 'resume'), [[a], [b]])
  assert.deepEqual(groupApprovalDockCards([a, b], 'inline'), [[a, b]])
  assert.deepEqual(groupApprovalDockCards([], 'resume'), [])
  assert.deepEqual(groupApprovalDockCards(null, 'inline'), [])
})
