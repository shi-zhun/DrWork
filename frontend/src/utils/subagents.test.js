import test from 'node:test'
import assert from 'node:assert/strict'
import {
  taskDescription, isSubagentFailure, buildSubagentGroups, buildSubagentViewMessages,
  buildSubtaskDispatchItems
} from './subagents.js'

test('taskDescription: 解析参数里的 description，非法参数回退「子任务」', () => {
  assert.equal(taskDescription('{"description":"改demo-A","prompt":"x"}'), '改demo-A')
  assert.equal(taskDescription('not-json'), '子任务')
  assert.equal(taskDescription('{}'), '子任务')
  assert.equal(taskDescription(null), '子任务')
})

test('isSubagentFailure: 失败结案/未执行算失败，正常报告与空结果不算', () => {
  assert.equal(isSubagentFailure('## 子任务结案报告：x\n结论：失败：模型超时'), true)
  assert.equal(isSubagentFailure('task 未执行：缺少 prompt'), true)
  assert.equal(isSubagentFailure('未执行：同一回合已有子任务在跑'), true)
  assert.equal(isSubagentFailure('## 子任务结案报告：x\n结论：已完成'), false)
  assert.equal(isSubagentFailure(''), false)
})

test('buildSubagentGroups: 按用户轮次归组，最新轮次在前；实时项与持久化按 taskCallId 去重', () => {
  const messages = [
    { id: 'u1', role: 'user', content: '第一轮问题' },
    { id: 'a1', role: 'assistant', content: '', toolInvocations: [{ id: 'call_old', name: 'task', arguments: '{}' }] },
    { id: 'u2', role: 'user', content: '第二轮：并行改两个文件' },
    { id: 'a2', role: 'assistant', content: '', toolInvocations: [{ id: 'call_1', name: 'task', arguments: '{}' }, { id: 'call_2', name: 'task', arguments: '{}' }] }
  ]
  const runs = [
    { id: 'sub_old', taskCallId: 'call_old', description: '旧任务', status: 'done' },
    { id: 'sub_1', taskCallId: 'call_1', description: '改demo-A', status: 'failed' }
  ]
  const live = [
    { taskCallId: 'call_1', description: '改demo-A', status: 'done' }, // 已持久化，应去重
    { taskCallId: 'call_2', description: '改demo-B', status: 'running' } // 实时项，归到最新轮次
  ]
  const groups = buildSubagentGroups({ runs, live, messages })
  assert.equal(groups.length, 2)
  assert.match(groups[0].label, /第 2 次提问/)
  assert.equal(groups[0].children.length, 2)
  assert.equal(groups[0].children[0].value, 'sub_1')
  assert.equal(groups[0].children[0].status, 'failed')
  assert.equal(groups[0].children[1].value, 'live:call_2')
  assert.equal(groups[0].children[1].disabled, true)
  assert.match(groups[1].label, /第 1 次提问/)
  assert.equal(groups[1].children[0].taskCallId, 'call_old')
})

test('buildSubagentGroups: 无子任务返回空数组', () => {
  assert.deepEqual(buildSubagentGroups({ runs: [], live: [], messages: [] }), [])
})

test('buildSubtaskDispatchItems: 消息内子任务块按持久化记录/结果状态映射，缺记录时退回时间线标识', () => {
  const msg = {
    role: 'assistant',
    toolInvocations: [
      { id: 'c1', name: 'task', arguments: '{"description":"改A"}' },
      { id: 'c2', name: 'task', arguments: '{"description":"改B"}', result: '## 子任务结案报告：改B\n结论：失败' },
      { id: 'r1', name: 'workspace_read', arguments: '{"path":"a.txt"}' }
    ]
  }
  const runs = { c1: { id: 'sub_1', taskCallId: 'c1', description: '改A', status: 'failed' } }
  const items = buildSubtaskDispatchItems(msg, runs)
  assert.deepEqual(items.map((x) => [x.id, x.description, x.status, x.runId]), [
    ['c1', '改A', 'failed', 'sub_1'],
    ['c2', '改B', 'failed', '']
  ])
  const fallback = buildSubtaskDispatchItems(
    { role: 'assistant' },
    {},
    [{ kind: 'subtask', id: 'c9', description: '改C', status: 'done' }, { kind: 'reason', text: '想' }]
  )
  assert.deepEqual(fallback.map((x) => [x.id, x.description, x.status]), [['c9', '改C', 'done']])
})

test('buildSubagentViewMessages: 把子任务原始消息转成只读对话气泡（思考/工具往返/结论）', () => {
  const detail = {
    run: {
      id: 'sub_1', description: '改demo-A', status: 'done', model: 'm1',
      rounds: 2, toolCalls: 1, tokens: 30,
      createdAt: '2026-12-29T11:00:00', finishedAt: '2026-12-29T11:00:04'
    },
    prompt: '把 A 改成 B',
    report: '## 子任务结案报告：改demo-A\n结论：改完了',
    messages: [
      { role: 'user', content: '把 A 改成 B' },
      { role: 'assistant', content: '我先改一下', reasoningContent: '先看文件', model: 'm1',
        toolCalls: [{ id: 'c1', name: 'workspace_edit', arguments: '{"path":"a.txt"}' }] },
      { role: 'tool', toolCallId: 'c1', name: 'workspace_edit', content: '[workspace_edit] a.txt 已修改\n[workspace-op:op_1]' },
      { role: 'assistant', content: '改完了', reasoningContent: '确认结果', model: 'm1' }
    ]
  }
  const msgs = buildSubagentViewMessages(detail, 's1')
  assert.equal(msgs.length, 2)
  assert.equal(msgs[0].role, 'user')
  assert.equal(msgs[0].content, '把 A 改成 B')
  const a = msgs[1]
  assert.equal(a.role, 'assistant')
  assert.equal(a.content, '我先改一下\n\n改完了')
  assert.equal(a.reasoningContent, '先看文件确认结果')
  assert.equal(a.toolInvocations.length, 1)
  assert.equal(a.toolInvocations[0].name, 'workspace_edit')
  assert.equal(a.toolInvocations[0].result, '[workspace_edit] a.txt 已修改\n[workspace-op:op_1]')
  assert.equal(a.toolInvocations[0].opId, 'op_1')
  assert.equal(a.durationMs, 4000)
  assert.equal(a.sessionId, 's1')
})
