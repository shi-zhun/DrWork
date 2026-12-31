import test from 'node:test'
import assert from 'node:assert/strict'
import { nextTextareaScrollTop } from './textareaScroll.js'

test('nextTextareaScrollTop: 内容未超高时回到顶部', () => {
  assert.equal(
    nextTextareaScrollTop({ scrollTop: 120, maxScrollTop: 0, overflows: false, caretAtEnd: true }),
    0
  )
})

test('nextTextareaScrollTop: 光标在末尾时继续贴底', () => {
  assert.equal(
    nextTextareaScrollTop({ scrollTop: 80, maxScrollTop: 384, overflows: true, caretAtEnd: true }),
    384
  )
})

test('nextTextareaScrollTop: 在中间编辑时保留原滚动位置', () => {
  assert.equal(
    nextTextareaScrollTop({ scrollTop: 80, maxScrollTop: 384, overflows: true, caretAtEnd: false }),
    80
  )
})

test('nextTextareaScrollTop: 内容缩短后仍超高时夹到新的最大滚动位置', () => {
  assert.equal(
    nextTextareaScrollTop({ scrollTop: 340, maxScrollTop: 280, overflows: true, caretAtEnd: false }),
    280
  )
})

test('nextTextareaScrollTop: 首次粘贴长文（光标在末尾）滚到末尾显示光标', () => {
  assert.equal(
    nextTextareaScrollTop({ scrollTop: 0, maxScrollTop: 356, overflows: true, caretAtEnd: true }),
    356
  )
})
