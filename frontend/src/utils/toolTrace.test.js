import test from 'node:test'
import assert from 'node:assert/strict'
import { buildTraceSegments, describeTool, execBadge } from './toolTrace.js'

/**
 * 历史消息的思考流还原规则 —— 后端只存"每段思考多少字 + 接着调了哪个工具"，
 * 前端按累加偏移切 reasoningContent。切片错位、工具配对错了，用户看到的过程就是假的。
 */

test('按 trace 切片还原 想→做→想，工具按 id 配对', () => {
  const segs = buildTraceSegments({
    reasoningContent: '想了一段又想了一段',
    trace: [
      { t: 'reason', n: 4 },
      { t: 'tool', id: 'call_a' },
      { t: 'reason', n: 5 }
    ],
    toolInvocations: [
      { id: 'call_a', name: 'workspace_read', arguments: '{"path":"a.txt"}' }
    ]
  })

  assert.deepEqual(segs.map(s => s.kind), ['reason', 'tool', 'reason'])
  assert.equal(segs[0].text, '想了一段')
  assert.equal(segs[2].text, '又想了一段')
  assert.equal(segs[1].name, 'workspace_read')
  assert.equal(segs[1].id, 'call_a')
})

test('老消息没有 trace：退回整段思考 + 全部工具', () => {
  const segs = buildTraceSegments({
    reasoningContent: '整段思考',
    toolInvocations: [{ id: 'x', name: 'calculator', arguments: '{}' }]
  })

  assert.deepEqual(segs.map(s => s.kind), ['reason', 'tool'])
  assert.equal(segs[0].text, '整段思考')
})

test('工具 id 对不上时不张冠李戴，未引用的调用补在末尾', () => {
  const segs = buildTraceSegments({
    reasoningContent: '想了',
    trace: [{ t: 'reason', n: 2 }, { t: 'tool', id: 'missing' }],
    toolInvocations: [{ id: 'real', name: 'web_search', arguments: '{}' }]
  })

  assert.deepEqual(segs.map(s => s.kind), ['reason', 'tool'])
  assert.equal(segs[1].id, 'real', '配对失败也不能把别的调用顶到这一步上')
})

test('历史工具步骤保留 opId，展开时才能按版本链拉 diff', () => {
  const segs = buildTraceSegments({
    trace: [{ t: 'tool', id: 'call_e' }],
    toolInvocations: [{
      id: 'call_e',
      name: 'workspace_edit',
      arguments: '{"path":"a.txt"}',
      result: '[workspace_edit] a.txt 已修改 (替换 1 处)',
      opId: 'op_1'
    }]
  })

  assert.equal(segs[0].kind, 'tool')
  assert.equal(segs[0].opId, 'op_1')
})

test('切片没覆盖完的思考尾段补回来，不丢文字', () => {
  const segs = buildTraceSegments({
    reasoningContent: '第一段文字后面还有',
    trace: [{ t: 'reason', n: 3 }]
  })

  assert.equal(segs.length, 2)
  assert.equal(segs[0].text, '第一段')
  assert.equal(segs[1].text, '文字后面还有')
})

/**
 * 命令步骤的行内小标（V4.0）。
 * <p>命令是"撤不回"的操作，用户不展开结果也必须一眼看到成功还是失败；
 * 解析不出来时返回 null（界面少一个小标），而不是猜一个结论。
 */
test('命令成功显示退出码，失败/超时/拒绝各自成标', () => {
  assert.deepEqual(execBadge('workspace_exec', '命令: npm run build\n退出码: 0 (成功)\n'), { text: 'exit 0', ok: true })
  assert.deepEqual(execBadge('workspace_exec', '退出码: 1 (失败)'), { text: 'exit 1', ok: false })
  assert.deepEqual(execBadge('workspace_exec', '状态: 超时(60 秒)已强制终止'), { text: '超时', ok: false })
  assert.deepEqual(execBadge('workspace_exec', '操作失败: 禁止执行递归强删（`rm -rf`）'), { text: '已拒绝', ok: false })
})

test('非命令工具、空结果、无法识别的文案都不出小标', () => {
  assert.equal(execBadge('workspace_read', '文件内容'), null)
  assert.equal(execBadge('workspace_exec', ''), null)
  assert.equal(execBadge('workspace_exec', null), null)
  assert.equal(execBadge('workspace_exec', '输出:\nhello'), null, '解析不出就少一个标，不要猜')
})

/**
 * 工具行的两段式：动作 + 目标。读了多少行/改了什么是结果层的事，由 toolEffect 解析，
 * 不再由前端从入参 offset/limit 推算 —— 推出来的数字与实际已读区间可能不一致。
 */
test('读文件只从入参给动作与目标，路径保留尾部', () => {
  const info = describeTool('workspace_read', JSON.stringify({
    path: 'D:\\Projects\\java-agent\\src\\main\\resources\\application.yml',
    offset: 820,
    limit: 300
  }))
  assert.equal(info.label, '已读取')
  assert.equal(info.target, '…\\java-agent\\src\\main\\resources\\application.yml')
  assert.equal(info.locator, undefined, '行区间由工具结果解析，不在入参里猜')
})

test('批量读说清读了几个文件', () => {
  const info = describeTool('workspace_read', JSON.stringify({ paths: ['a/A.java', 'b/B.java', 'c/C.java'] }))
  assert.equal(info.target, 'a/A.java 等 3 个')
  assert.equal(info.locator, undefined)
})

test('搜索把范围拼在关键词前，两次搜索才区分得开', () => {
  const info = describeTool('workspace_search', JSON.stringify({
    pattern: 'gpt-4o|claude-3',
    path: 'src/main/resources/application.yml'
  }))
  assert.equal(info.label, '已搜索')
  assert.equal(info.target, '…/resources/application.yml | gpt-4o|claude-3')
})

test('没有范围时不留悬空的分隔符', () => {
  assert.equal(describeTool('workspace_search', JSON.stringify({ pattern: '内置模型|builtin' })).target, '内置模型|builtin')
})

test('present_files 交付与撤回两种动作分开显示', () => {
  const delivered = describeTool('present_files', JSON.stringify({ files: ['report.md'] }))
  assert.equal(delivered.label, '已交付')
  assert.equal(delivered.target, 'report.md')

  const removed = describeTool('present_files', JSON.stringify({ remove: ['temp.md'] }))
  assert.equal(removed.label, '已移除')
  assert.equal(removed.target, 'temp.md')

  const removedWithEmptyFiles = describeTool('present_files', JSON.stringify({ files: [], remove: ['temp.md'] }))
  assert.equal(removedWithEmptyFiles.label, '已移除')
})

test('不同文件动作使用不同图标，未知工具退回通用图标', () => {
  const actions = ['workspace_read', 'workspace_write', 'workspace_edit', 'workspace_delete']
  const icons = actions.map((name) => describeTool(name, '{"path":"a.js"}').icon)
  assert.equal(new Set(icons).size, actions.length, '读/写/改/删应各有独立图标')
  for (const icon of icons) assert.ok(Array.isArray(icon) && icon.length > 0)
  const generic = describeTool('some_tool', '{}').icon
  assert.ok(Array.isArray(generic) && generic.length > 0)
})

test('子智能体任务行显示「已派发」与任务短标题', () => {
  const info = describeTool('task', JSON.stringify({ description: '统一日志格式', prompt: '把 src/A.java 的日志统一' }))
  assert.equal(info.label, '已派发')
  assert.equal(info.target, '统一日志格式')
})

test('思考流历史把 task 子任务收成一行轻量标识，不展开成工具步骤', () => {
  const segs = buildTraceSegments({
    reasoningContent: '想了',
    trace: [{ t: 'reason', n: 2 }, { t: 'tool', id: 't1' }, { t: 'tool', id: 'r1' }],
    toolInvocations: [
      { id: 't1', name: 'task', arguments: '{"description":"改A"}' },
      { id: 'r1', name: 'workspace_read', arguments: '{"path":"a.txt"}' }
    ]
  })
  assert.deepEqual(segs.map(s => s.kind), ['reason', 'subtask', 'tool'])
  assert.equal(segs[1].description, '改A')
  assert.equal(segs[1].status, 'done')
  assert.equal(segs.some(s => s.kind === 'tool' && s.name === 'task'), false)
  assert.ok(segs.some(s => s.kind === 'tool' && s.name === 'workspace_read'))

  const failed = buildTraceSegments({
    toolInvocations: [{ id: 't2', name: 'task', arguments: '{"description":"改B"}', result: '结论：失败\n超时' }]
  })
  assert.deepEqual(failed.map(s => s.kind), ['subtask'])
  assert.equal(failed[0].description, '改B')
  assert.equal(failed[0].status, 'failed')

  const noTrace = buildTraceSegments({
    toolInvocations: [{ id: 't1', name: 'task', arguments: '{}' }, { id: 'r1', name: 'workspace_read', arguments: '{}' }]
  })
  assert.deepEqual(noTrace.map(s => s.kind), ['subtask', 'tool'])
  assert.equal(noTrace[1].name, 'workspace_read')
})

test('未收录的工具退回原名，不报错也不编摘要', () => {
  const info = describeTool('some_tool', '{"x":1}')
  assert.equal(info.label, 'some_tool')
  assert.equal(info.target, '')
  assert.equal(info.locator, undefined)
})
