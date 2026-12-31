import test from 'node:test'
import assert from 'node:assert/strict'
import { mergeAssistantTurn } from './assistantTurn.js'

const detail = (input, output, extra = {}) => ({
  input, output, total: input + output, cacheRead: 0, cacheWrite: 0, cacheMiss: input,
  reasoning: 0, answer: output, calls: [{ model: 'm', input, output }], ...extra
})

test('mergeAssistantTurn: 一个回合的多段思考/工具/正文合并为一条', () => {
  const first = {
    id: 'a1', role: 'assistant', seq: 9, content: '先看一下文件', reasoningContent: '想一想',
    toolInvocations: [{ name: 'workspace_read', result: 'ok' }], images: [{ url: 'u1' }, { url: 'u2' }],
    widgets: ['w1'], tokenUsage: 100, tokenDetail: detail(60, 40, { cacheRead: 10, cacheWrite: 5, cacheMiss: 45 }),
    durationMs: 1000, createdAt: '2026-01-01T00:00:00Z', sources: [{ title: 's1' }]
  }
  const second = {
    id: 'a2', role: 'assistant', seq: 12, content: '', reasoningContent: '继续想',
    toolInvocations: [{ name: 'workspace_exec', result: 'ok' }], images: [{ url: 'u2' }, { url: 'u3' }],
    widgets: ['w2'], tokenUsage: 50, tokenDetail: detail(30, 20), durationMs: 500,
    createdAt: '2026-01-01T00:00:01Z'
  }
  const third = {
    id: 'a3', role: 'assistant', seq: 15, content: '最终回答', reasoningContent: '收尾',
    toolInvocations: [{ name: 'workspace_list', result: 'ok' }], tokenUsage: 200,
    tokenDetail: detail(150, 50, { cacheRead: 20, cacheWrite: 10, cacheMiss: 120 }),
    durationMs: 2000, createdAt: '2026-01-01T00:00:02Z', sources: [{ title: 's3' }]
  }

  const { msg, trace } = mergeAssistantTurn([first, second, third])

  assert.equal(msg.content, '最终回答')
  assert.equal(msg.reasoningContent, '想一想\n\n继续想\n\n收尾')
  assert.equal(msg.id, 'a3')
  assert.equal(msg.seq, 15)
  assert.equal(msg.createdAt, '2026-01-01T00:00:00Z')
  assert.equal(msg.toolInvocations.length, 3)
  assert.deepEqual(msg.images.map((i) => i.url), ['u1', 'u2', 'u3'])
  assert.deepEqual(msg.widgets, ['w1', 'w2'])
  assert.equal(msg.durationMs, 3500)
  assert.deepEqual(msg.sources, [{ title: 's3' }])
  assert.equal(msg.mergedParts.length, 3)
  assert.equal(msg.tokenDetail.total, 350)
  assert.equal(msg.tokenDetail.input, 240)
  assert.equal(msg.tokenDetail.output, 110)
  assert.equal(msg.tokenDetail.cacheRead, 30)
  assert.equal(msg.tokenDetail.cacheWrite, 15)
  assert.equal(msg.tokenDetail.cacheMiss, 195)
  assert.equal(msg.tokenUsage, 350)
  assert.equal(msg.tokenDetail.calls.length, 3)
  // 每段 assistant 各有一条思考 + 一次工具 => 3 段共 6 个时间线片段
  assert.equal(trace.length, 6)
})

test('mergeAssistantTurn: 最后一段没有正文时回退到最近一段有内容的文本', () => {
  const { msg } = mergeAssistantTurn([
    { id: 'a1', role: 'assistant', content: '先写到一半' },
    { id: 'a2', role: 'assistant', content: '  ' }
  ])
  assert.equal(msg.content, '先写到一半')
  assert.equal(msg.id, 'a2')
})

test('mergeAssistantTurn: 单条消息与空输入不改变原对象', () => {
  const only = { id: 'a1', role: 'assistant', content: 'hi', toolInvocations: [{ name: 'workspace_read' }] }
  const one = mergeAssistantTurn([only])
  assert.equal(one.msg, only)
  assert.ok(one.trace.length >= 1)
  assert.deepEqual(mergeAssistantTurn([]), { msg: null, trace: [] })
  assert.deepEqual(mergeAssistantTurn(null), { msg: null, trace: [] })
})
