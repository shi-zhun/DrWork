import { test } from 'node:test'
import assert from 'node:assert/strict'
import { KNOWN_LANGUAGES, monacoLanguageOf } from './codeLang.js'

test('monacoLanguageOf: 常见扩展名映射到 Monaco 语言 id', () => {
  assert.equal(monacoLanguageOf('src/App.vue'), 'html')
  assert.equal(monacoLanguageOf('src/index.ts'), 'typescript')
  assert.equal(monacoLanguageOf('src/util.mjs'), 'javascript')
  assert.equal(monacoLanguageOf('pom.xml'), 'xml')
  assert.equal(monacoLanguageOf('package.json'), 'json')
  assert.equal(monacoLanguageOf('README.md'), 'markdown')
  assert.equal(monacoLanguageOf('Dockerfile'), 'dockerfile')
  assert.equal(monacoLanguageOf('docker/prod.Dockerfile'), 'dockerfile')
  assert.equal(monacoLanguageOf('main.c'), 'cpp')
  assert.equal(monacoLanguageOf('config/app.yml'), 'yaml')
  assert.equal(monacoLanguageOf('a/b/notes.txt'), 'plaintext')
  assert.equal(monacoLanguageOf(''), 'plaintext')
})

test('monacoLanguageOf: 所有输出都在已知语言集合内', () => {
  for (const p of ['a.js', 'a.py', 'a.go', 'a.rs', 'a.rb', 'a.php', 'a.cs', 'a.kt', 'a.proto']) {
    assert.ok(KNOWN_LANGUAGES.has(monacoLanguageOf(p)), p)
  }
})
