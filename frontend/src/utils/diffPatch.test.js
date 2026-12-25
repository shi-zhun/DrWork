import { test } from 'node:test'
import assert from 'node:assert/strict'
import { buildUnifiedPatch, hasLegacyLines } from './diffPatch.js'

test('buildUnifiedPatch: 空数组 / 旧版文本行返回空串', () => {
  assert.equal(buildUnifiedPatch([], 'a.js'), '')
  assert.equal(buildUnifiedPatch(['@@ -1 +1 @@', '+a'], 'a.js'), '')
  assert.equal(hasLegacyLines(['@@ -1 +1 @@']), true)
  assert.equal(hasLegacyLines([{ type: 'hunk', text: '@@' }]), true)
  assert.equal(hasLegacyLines([{ type: 'equal', text: 'a', oldNo: 1, newNo: 1 }]), false)
})

test('buildUnifiedPatch: 纯新增用 /dev/null 一侧且 hunk 头为 -0,0', () => {
  const lines = [
    { type: 'add', oldNo: 0, newNo: 1, text: 'const a = 1', skipped: 0 },
    { type: 'add', oldNo: 0, newNo: 2, text: '', skipped: 0 }
  ]
  assert.equal(
    buildUnifiedPatch(lines, 'src/new.js'),
    '--- /dev/null\n+++ src/new.js\n@@ -0,0 +1,2 @@\n+const a = 1\n+\n'
  )
})

test('buildUnifiedPatch: 纯删除用 /dev/null 一侧，起始行 = 旧文件首行', () => {
  const lines = [
    { type: 'del', oldNo: 1, newNo: 0, text: 'old1', skipped: 0 },
    { type: 'del', oldNo: 2, newNo: 0, text: 'old2', skipped: 0 }
  ]
  assert.equal(
    buildUnifiedPatch(lines, 'src/old.js'),
    '--- src/old.js\n+++ /dev/null\n@@ -1,2 +0,0 @@\n-old1\n-old2\n'
  )
})

test('buildUnifiedPatch: skip 切分 hunk，行号/计数按 hunk 内实际行计算', () => {
  const lines = [
    { type: 'skip', oldNo: 1, newNo: 1, skipped: 5 },
    { type: 'equal', oldNo: 6, newNo: 6, text: 'a', skipped: 0 },
    { type: 'del', oldNo: 7, newNo: 0, text: 'b', skipped: 0 },
    { type: 'add', oldNo: 0, newNo: 7, text: 'B', skipped: 0 },
    { type: 'equal', oldNo: 8, newNo: 8, text: 'c', skipped: 0 },
    { type: 'skip', oldNo: 9, newNo: 9, text: '', skipped: 10 }
  ]
  assert.equal(
    buildUnifiedPatch(lines, 'a.js'),
    '--- a.js\n+++ a.js\n@@ -6,3 +6,3 @@\n a\n-b\n+B\n c\n'
  )
})

test('buildUnifiedPatch: 前置新增块（无上下文）起始行按另一侧 -1 推出', () => {
  const lines = [
    { type: 'equal', oldNo: 1, newNo: 1, text: 'head', skipped: 0 },
    { type: 'skip', oldNo: 2, newNo: 2, text: '', skipped: 3 },
    { type: 'add', oldNo: 0, newNo: 5, text: 'inserted', skipped: 0 }
  ]
  assert.equal(
    buildUnifiedPatch(lines, 'b.txt'),
    '--- b.txt\n+++ b.txt\n@@ -1,1 +1,1 @@\n head\n@@ -4,0 +5,1 @@\n+inserted\n'
  )
})

test('buildUnifiedPatch: 同一数组对象复用缓存结果', () => {
  const lines = [{ type: 'add', oldNo: 0, newNo: 1, text: 'x', skipped: 0 }]
  const first = buildUnifiedPatch(lines, 'x.txt')
  assert.equal(buildUnifiedPatch(lines, 'x.txt'), first)
  assert.notEqual(buildUnifiedPatch(lines, 'y.txt'), first)
})
