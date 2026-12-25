import test from 'node:test'
import assert from 'node:assert/strict'
import { renderCitations } from './citations.js'

/**
 * 正文引用角标：弱化与合并的回归用例。
 * <p>合并后仍要保证每个数字各自带 data-cite 可点；没有来源时保留原标记，不出现死角标。
 */

const kb = { title: '手册', content: '片段' }
const web = (n) => ({ title: `T${n}`, url: `https://example.com/${n}` })

test('单个引用：网页来源渲染为外链角标', () => {
  const html = renderCitations('<p>结论[[1]]。</p>', [web(1)])
  assert.match(html, /<a class="cite" data-cite="1" href="https:\/\/example\.com\/1" target="_blank" rel="noopener noreferrer"><span class="cite-num">1<\/span><\/a>/)
})

test('单个引用：知识库来源无链接，渲染为 span', () => {
  const html = renderCitations('<p>结论[1]。</p>', [kb])
  assert.equal(html, '<p>结论<span class="cite" data-cite="1"><span class="cite-num">1</span></span>。</p>')
})

test('连续引用合并成一枚胶囊，每个数字仍可单独点击', () => {
  const html = renderCitations('<p>结论[[1]][[4]]。</p>', [web(1), kb, kb, web(4)])
  assert.match(html, /^<p>结论<span class="cite-group"><a class="cite" data-cite="1"/)
  assert.match(html, /<\/span><\/a><span class="cite-sep">,<\/span><a class="cite" data-cite="4"/)
  assert.match(html, /<\/a><\/span>。<\/p>$/)
})

test('引用之间夹空白也合并', () => {
  const html = renderCitations('<p>结论[1] [4]。</p>', [web(1), kb, kb, web(4)])
  assert.match(html, /<span class="cite-group">/)
})

test('没有来源时保留原标记，不渲染死角标', () => {
  const html = renderCitations('<p>数组下标[1]不是引用。</p>', [])
  assert.equal(html, '<p>数组下标[1]不是引用。</p>')
  assert.doesNotMatch(html, /class="cite"/)
})

test('非 http(s) 来源不生成 href，防属性逃逸与脚本链接', () => {
  const html = renderCitations('<p>结论[1]</p>', [{ title: 'x', url: 'javascript:alert(1)' }])
  assert.doesNotMatch(html, /href=/)
  assert.match(html, /<span class="cite" data-cite="1">/)
})

test('markdown 链接形式 [1](url) 不被当成引用角标', () => {
  const html = renderCitations('<p>[1](https://example.com)</p>', [web(1)])
  assert.equal(html, '<p>[1](https://example.com)</p>')
})
