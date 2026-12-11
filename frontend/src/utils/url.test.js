import { describe, it } from 'node:test'
import assert from 'node:assert/strict'
import { safeHttpUrl, escapeAttr } from './url.js'

describe('safeHttpUrl', () => {
  it('放行 http/https 与站内相对路径', () => {
    assert.equal(safeHttpUrl('https://example.com/a?b=1'), 'https://example.com/a?b=1')
    assert.equal(safeHttpUrl('http://example.com'), 'http://example.com')
    assert.equal(safeHttpUrl('/api/files/generated/x.png'), '/api/files/generated/x.png')
  })
  it('拒绝 javascript:/data:/协议相对与空值', () => {
    assert.equal(safeHttpUrl('javascript:alert(1)'), null)
    assert.equal(safeHttpUrl('JaVaScRiPt:alert(1)'), null)
    assert.equal(safeHttpUrl('data:text/html,<script>1</script>'), null)
    assert.equal(safeHttpUrl('//evil.example/x'), null)
    assert.equal(safeHttpUrl(''), null)
    assert.equal(safeHttpUrl(null), null)
    assert.equal(safeHttpUrl(undefined), null)
    assert.equal(safeHttpUrl(42), null)
  })
})

describe('escapeAttr', () => {
  it('引号与尖括号被转义, 不能逃逸属性', () => {
    assert.equal(escapeAttr('x" onclick="alert(1)'), 'x&quot; onclick=&quot;alert(1)')
    assert.equal(escapeAttr('<a>&'), '&lt;a&gt;&amp;')
  })
})
