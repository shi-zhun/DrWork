import { extOf } from './artifact.js'

/**
 * 扩展名 → Monaco 语言 id。
 *
 * <p>只映射 Monaco 0.58 definitions 里真实注册了的 id（`languages/definitions/<id>/register.js`），
 * JSON 走 `languages/features/json`。未识别的扩展名统一 plaintext，不强行猜一个语言 ——
 * 猜错会导致高亮成完全错误的语法，比不高亮更误导。本模块不 import monaco，可单测。
 */
const EXT_LANGUAGE = {
  js: 'javascript', mjs: 'javascript', cjs: 'javascript', jsx: 'javascript', es6: 'javascript',
  ts: 'typescript', tsx: 'typescript', mts: 'typescript', cts: 'typescript',
  json: 'json', jsonc: 'json',
  html: 'html', htm: 'html', xhtml: 'html', vue: 'html', svelte: 'html', jsp: 'html', asp: 'html', aspx: 'html',
  xml: 'xml', svg: 'xml', xsd: 'xml', xsl: 'xml', xslt: 'xml', xaml: 'xml', plist: 'xml',
  css: 'css', scss: 'scss', less: 'less',
  md: 'markdown', markdown: 'markdown', mdx: 'markdown', mdown: 'markdown', mkdn: 'markdown', mkd: 'markdown',
  py: 'python', pyw: 'python',
  java: 'java', jav: 'java',
  kt: 'kotlin', kts: 'kotlin',
  go: 'go', rs: 'rust', rb: 'ruby', php: 'php',
  c: 'cpp', h: 'cpp', cc: 'cpp', cpp: 'cpp', cxx: 'cpp', hpp: 'cpp', hh: 'cpp', hxx: 'cpp',
  cs: 'csharp', csx: 'csharp',
  sh: 'shell', bash: 'shell', zsh: 'shell',
  ps1: 'powershell', psm1: 'powershell', psd1: 'powershell',
  bat: 'bat', cmd: 'bat',
  sql: 'sql', mysql: 'sql', pgsql: 'sql',
  yml: 'yaml', yaml: 'yaml',
  ini: 'ini', cfg: 'ini', conf: 'ini', properties: 'ini', toml: 'ini', env: 'ini',
  dockerfile: 'dockerfile',
  proto: 'proto',
  lua: 'lua', r: 'r', swift: 'swift', scala: 'scala', sc: 'scala',
  graphql: 'graphql', gql: 'graphql',
  hcl: 'hcl', tf: 'hcl', tfvars: 'hcl',
  pl: 'perl', pm: 'perl',
  dart: 'dart', ex: 'elixir', exs: 'elixir', clj: 'clojure', cljs: 'clojure', cljc: 'clojure'
}

export function monacoLanguageOf(path) {
  if (!path) return 'plaintext'
  const norm = String(path).replace(/\\/g, '/')
  const base = norm.slice(norm.lastIndexOf('/') + 1)
  if (/^dockerfile/i.test(base)) return 'dockerfile'
  return EXT_LANGUAGE[extOf(norm)] || 'plaintext'
}

/** 所有会被 monaco.js 按需注册的语言 id（供单测校验映射表里没有拼错的 id） */
export const KNOWN_LANGUAGES = new Set([...Object.values(EXT_LANGUAGE), 'dockerfile', 'plaintext'])
