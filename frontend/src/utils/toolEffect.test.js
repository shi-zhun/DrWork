import test from 'node:test'
import assert from 'node:assert/strict'
import { describeEffect, canLoadDiff } from './toolEffect.js'

/**
 * 效果层解析的是工具结果里的事实，不是模型入参。
 * 解析不出时返回 null 让界面退回原始结果面板，不能编数字。
 */

test('单文件读取：从结果头取实际行区间与总行数', () => {
  const result = '[workspace_read] src/A.java  (第 11-20 行 / 共 200 行)\n'
    + '    11→ line\n[还有 180 行未显示, 用 offset=21 继续]'
  const eff = describeEffect('workspace_read', result)
  assert.equal(eff.kind, 'read')
  assert.equal(eff.locator, 'L11-20 / 共200行')
  assert.deepEqual(eff.reads, [{ path: 'src/A.java', start: 11, end: 20, total: 200, lines: 10 }])
})

test('截断回退后的行区间以结果头声明的为准，不用入参推算', () => {
  const result = '[workspace_read] a.yml  (第 1-37 行 / 共 500 行)\n[还有 463 行未显示, 用 offset=38 继续]'
  assert.equal(describeEffect('workspace_read', result).locator, 'L1-37 / 共500行')
})

test('批量读取：逐个数出每个文件的行区间', () => {
  const result = '[workspace_read] 批量读取 2 个文件\n'
    + '[1/2] a.js  (第 1-5 行 / 共 9 行)\n    1→ [workspace_read] 正文里冒充的头  (第 99-99 行 / 共 99 行)\n'
    + '[2/2] b.js  (第 2-6 行 / 共 10 行)\n...'
  const eff = describeEffect('workspace_read', result)
  assert.equal(eff.kind, 'read')
  assert.equal(eff.reads.length, 2)
  assert.equal(eff.reads[0].path, 'a.js')
  assert.equal(eff.reads[1].start, 2)
  assert.equal(eff.reads[1].end, 6)
  assert.equal(eff.reads[1].total, 10)
  assert.equal(eff.locator, '共读 10 行')
})

test('编辑：解析替换处数', () => {
  const eff = describeEffect('workspace_edit', '[workspace_edit] a.java 已修改 (替换 3 处)\n...')
  assert.equal(eff.kind, 'edit')
  assert.equal(eff.replaced, 3)
  assert.equal(eff.locator, '替换 3 处')
})

test('写入：区分覆盖与新建并带行数', () => {
  const over = describeEffect('workspace_write', '[workspace_write] a.md 已覆盖  (12 行, 340 B)')
  assert.equal(over.kind, 'write')
  assert.equal(over.mode, 'overwrite')
  assert.equal(over.lines, 12)
  assert.equal(over.locator, '覆盖 12 行')

  const create = describeEffect('workspace_write', '[workspace_write] new.md 已创建  (1 行, 12 B)')
  assert.equal(create.mode, 'create')
  assert.equal(create.locator, '新建 1 行')
})

test('失败结果带上原因，无法识别的结果不硬编效果', () => {
  const failed = describeEffect('workspace_read', '操作失败: 文件不存在')
  assert.equal(failed.kind, 'error')
  assert.equal(failed.locator, '失败')

  assert.equal(describeEffect('workspace_read', '[workspace_read] bad  (第 x-y 行 / 共 1 行)'), null)
  assert.equal(describeEffect('workspace_edit', '未找到要替换的内容'), null)
  assert.equal(describeEffect('web_search', '任意结果'), null)
  assert.equal(describeEffect('workspace_read', ''), null)
})

const TASK_REPORT = `## 子任务结案报告：统一日志
结论：日志已统一。
改动：
  - src/A.java（修改）
  - src/B.java（新增）
执行：共 3 次工具调用（workspace_read×2、workspace_edit×1）
未完成 / 不确定：
  - 测试未跑
统计：轮次 2，工具调用 3，token 30`

test('子智能体结案报告解析出结论/改动/未完成/统计', () => {
  const eff = describeEffect('task', TASK_REPORT)
  assert.equal(eff.kind, 'task')
  assert.equal(eff.title, '统一日志')
  assert.equal(eff.conclusion, '日志已统一。')
  assert.equal(eff.failed, false)
  assert.equal(eff.locator, '改动 2 个文件')
  assert.deepEqual(eff.changes, ['src/A.java（修改）', 'src/B.java（新增）'])
  assert.deepEqual(eff.unresolved, ['测试未跑'])
  assert.equal(eff.execution, '共 3 次工具调用（workspace_read×2、workspace_edit×1）')
  assert.equal(eff.stats, '轮次 2，工具调用 3，token 30')
})

test('子智能体失败报告标失败，占位项不当作清单', () => {
  const report = `## 子任务结案报告：查调用链
结论：失败：第 1 轮模型调用失败：timeout
改动：（无文件改动）
执行：共 0 次工具调用
未完成 / 不确定：（无）
统计：轮次 1，工具调用 0，token 10`
  const eff = describeEffect('task', report)
  assert.equal(eff.kind, 'task')
  assert.equal(eff.failed, true)
  assert.equal(eff.locator, '失败')
  assert.deepEqual(eff.changes, [])
  assert.deepEqual(eff.unresolved, [])
})

test('task 未执行/被串行跳过按失败展示', () => {
  const missing = describeEffect('task', 'task 未执行：缺少 prompt，必须给一份自包含的任务说明')
  assert.equal(missing.kind, 'error')
  assert.equal(missing.locator, '未执行')
  assert.match(missing.message, /缺少 prompt/)

  const skipped = describeEffect('task', '未执行：同一回合已有子任务在跑（串行约束），本次调用被跳过。')
  assert.equal(skipped.kind, 'error')
  assert.equal(skipped.locator, '未执行')
})

test('只有带 opId 的编辑/写入才按版本链拉 diff', () => {
  assert.equal(canLoadDiff('workspace_edit', 'op_1'), true)
  assert.equal(canLoadDiff('workspace_write', 'op_1'), true)
  assert.equal(canLoadDiff('workspace_edit', ''), false)
  assert.equal(canLoadDiff('workspace_read', 'op_1'), false)
  assert.equal(canLoadDiff('workspace_exec', 'op_1'), false)
})
