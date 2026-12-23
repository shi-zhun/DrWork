import test from 'node:test'
import assert from 'node:assert/strict'
import { normalizeSkillRow, skillOriginOf, formatSkillErrors } from './skillItem.js'

test('normalizeSkillRow 对齐 disabled/enabled、id 与小写 source', () => {
  const row = normalizeSkillRow({ name: 's1', source: 'BUILTIN', disabled: true })
  assert.equal(row.id, 's1')
  assert.equal(row.enabled, false)
  assert.equal(row.source, 'builtin')
  assert.equal(normalizeSkillRow({ name: 's2', disabled: false }).enabled, true)
  assert.equal(normalizeSkillRow({ name: 's3', enabled: true }).enabled, true)
})

test('skillOriginOf 区分内置、市场引入与本地自建', () => {
  assert.equal(skillOriginOf({ source: 'BUILTIN' }).key, 'builtin')
  assert.equal(skillOriginOf({ source: 'user', sourceRef: 'skillhub:@ns/slug' }).key, 'market')
  assert.equal(skillOriginOf({ source: 'user', sourceRef: 'skillhub:@ns/slug' }).ref, '@ns/slug')
  assert.equal(skillOriginOf({ source: 'market' }).key, 'market')
  assert.equal(skillOriginOf({ source: 'USER', sourceRef: null }).key, 'local')
})

test('formatSkillErrors 展开前 3 条路径与原因并汇总总数', () => {
  assert.equal(formatSkillErrors([]), '')
  assert.equal(formatSkillErrors(null), '')
  const errs = [
    { source: 'USER', path: '/a/SKILL.md', message: '缺 description' },
    { source: 'USER', path: '/b/SKILL.md', message: 'YAML 错误' },
    { source: 'USER', path: '/c/SKILL.md', message: 'name 非法' },
    { source: 'USER', path: '/d/SKILL.md', message: '第四条' }
  ]
  const text = formatSkillErrors(errs)
  assert.ok(text.includes('/a/SKILL.md：缺 description'))
  assert.ok(text.includes('/c/SKILL.md：name 非法'))
  assert.ok(!text.includes('/d/SKILL.md'))
  assert.ok(text.includes('共 4 条'))
})
