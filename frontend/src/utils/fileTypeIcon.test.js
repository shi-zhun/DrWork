import { test } from 'node:test'
import assert from 'node:assert/strict'
import { fileTypeIconOf } from './fileTypeIcon.js'

test('fileTypeIconOf 常见文件给对应品牌色图标', () => {
  assert.deepEqual(fileTypeIconOf('frontend/_check_artifact.html'), { label: '5', tone: 'html', small: false, kind: 'html' })
  assert.deepEqual(fileTypeIconOf('frontend\\demo.js'), { label: 'JS', tone: 'yellow', small: false, kind: '' })
  assert.equal(fileTypeIconOf('src/App.vue').tone, 'green')
  assert.equal(fileTypeIconOf('package.json').tone, 'amber')
  assert.equal(fileTypeIconOf('src/main.ts').tone, 'blue')
  assert.equal(fileTypeIconOf('README.md').label, 'MD')
  assert.equal(fileTypeIconOf('Dockerfile').tone, 'sky')
})

test('fileTypeIconOf 未收录扩展名给占位、无扩展名返回 null 交给动作图标', () => {
  const unknown = fileTypeIconOf('data/foo.xyz')
  assert.equal(unknown.label, 'XY')
  assert.equal(unknown.tone, 'slate')
  assert.equal(fileTypeIconOf('src'), null)
  assert.equal(fileTypeIconOf(''), null)
})
