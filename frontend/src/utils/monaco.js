/**
 * Monaco 的按需入口：只被 MonacoCodeViewer 动态 import，不进入任何首屏/主包 chunk。
 *
 * <p>不引 `editor.main.js`：它会把 84 个语言定义、LSP 特性与全部 contrib 一次性拉进来。
 * 这里只留只读查看需要的：editor.api（核心编辑区 + 颜色化）+ 查找/折叠/括号/复制/右键/词高亮，
 * 语言在打开文件时按扩展名逐个加载（见 utils/codeLang.js 与 LANG_MODULES）。
 */
import * as monaco from 'monaco-editor/editor/editor.api.js'
import EditorWorker from 'monaco-editor/editor/editor.worker.js?worker'
import JsonWorker from 'monaco-editor/languages/features/json/json.worker.js?worker'
import 'monaco-editor/features/find/register.js'
import 'monaco-editor/editor/contrib/clipboard/browser/clipboard.js'
import 'monaco-editor/editor/contrib/folding/browser/folding.js'
import 'monaco-editor/editor/contrib/bracketMatching/browser/bracketMatching.js'
import 'monaco-editor/editor/contrib/contextmenu/browser/contextmenu.js'
import 'monaco-editor/editor/contrib/wordHighlighter/browser/wordHighlighter.js'

const DARK_THEME_ID = 'dcdr-code-dark'
const LIGHT_THEME_ID = 'dcdr-code-light'

const FALLBACK = {
  dark: {
    bg: '#0b101c', fg: '#dbe4f5', dim: '#8fa3c8', bar: '#111827',
    border: '#ffffff1a', selection: '#2ea7ff61', comment: '#7d88a6',
    keyword: '#c678dd', string: '#98c379', constant: '#d19a66', fn: '#61aeee', param: '#e5c07b'
  },
  light: {
    bg: '#ffffff', fg: '#1d1d1f', dim: '#6e6e73', bar: '#f5f5f7',
    border: '#1d1d1f1a', selection: '#0071e333', comment: '#6e7781',
    keyword: '#cf222e', string: '#0a3069', constant: '#0550ae', fn: '#8250df', param: '#953800'
  }
}

if (!globalThis.MonacoEnvironment) {
  globalThis.MonacoEnvironment = {
    getWorker(_workerId, label) {
      return label === 'json' ? new JsonWorker() : new EditorWorker()
    }
  }
}

function cssVar(name, fallback) {
  const v = getComputedStyle(document.documentElement).getPropertyValue(name).trim()
  return v || fallback
}

function currentThemeType() {
  if (typeof document === 'undefined') return 'dark'
  return document.documentElement.getAttribute('data-theme') === 'light' ? 'light' : 'dark'
}

/** 当前应当使用的 Monaco 主题 id（深/浅两套主题都从 --dcdr-codeview-* 令牌取色） */
export function activeThemeId() {
  return currentThemeType() === 'light' ? LIGHT_THEME_ID : DARK_THEME_ID
}

/** Monaco token 规则要的是不带 # 的 6 位 hex；颜色令牌本身保留 # 供 CSS/主题色使用 */
function tokenHex(value) {
  return String(value || '').replace(/^#/, '').slice(0, 6)
}

function readColors(type) {
  const fb = FALLBACK[type]
  return {
    bg: cssVar('--dcdr-codeview-bg', fb.bg),
    fg: cssVar('--dcdr-codeview-fg', fb.fg),
    dim: cssVar('--dcdr-codeview-dim', fb.dim),
    bar: cssVar('--dcdr-codeview-bar', fb.bar),
    border: cssVar('--dcdr-codeview-border', fb.border),
    selection: cssVar('--dcdr-codeview-selection', fb.selection),
    comment: cssVar('--dcdr-codeview-syn-comment', fb.comment),
    keyword: cssVar('--dcdr-codeview-syn-keyword', fb.keyword),
    string: cssVar('--dcdr-codeview-syn-string', fb.string),
    constant: cssVar('--dcdr-codeview-syn-constant', fb.constant),
    fn: cssVar('--dcdr-codeview-syn-function', fb.fn),
    param: cssVar('--dcdr-codeview-syn-parameter', fb.param)
  }
}

function applyMonacoTheme() {
  const type = currentThemeType()
  const c = readColors(type)
  const id = type === 'light' ? LIGHT_THEME_ID : DARK_THEME_ID
  monaco.editor.defineTheme(id, {
    base: type === 'light' ? 'vs' : 'vs-dark',
    inherit: true,
    rules: [
      { token: 'comment', foreground: tokenHex(c.comment), fontStyle: 'italic' },
      { token: 'keyword', foreground: tokenHex(c.keyword) },
      { token: 'string', foreground: tokenHex(c.string) },
      { token: 'number', foreground: tokenHex(c.constant) },
      { token: 'type', foreground: tokenHex(c.fn) },
      { token: 'type.identifier', foreground: tokenHex(c.fn) },
      { token: 'delimiter', foreground: tokenHex(c.dim) }
    ],
    colors: {
      'editor.background': c.bg,
      'editor.foreground': c.fg,
      'editor.lineHighlightBackground': c.bg,
      'editor.selectionBackground': c.selection,
      'editor.inactiveSelectionBackground': c.selection,
      'editorLineNumber.foreground': c.dim,
      'editorLineNumber.activeForeground': c.fg,
      'editorCursor.foreground': c.fg,
      'editorGutter.background': c.bg,
      'editorIndentGuide.background1': c.border,
      'editorIndentGuide.activeBackground1': c.dim,
      'editorWidget.background': c.bar,
      'editorWidget.border': c.border,
      'editorInput.background': c.bg,
      'editorBracketMatch.background': c.selection,
      'editorBracketMatch.border': c.dim,
      'scrollbarSlider.background': c.border,
      'scrollbarSlider.hoverBackground': c.dim,
      'scrollbarSlider.activeBackground': c.dim
    }
  })
  monaco.editor.setTheme(id)
}

let themeReady = false
let themeObserver = null

/**
 * 把 theme.css 的 --dcdr-codeview-* 令牌翻译成 Monaco 主题，并监听 <html data-theme> 切换。
 * 只挂一个全局 observer（模块级），所有编辑器由 monaco.editor.setTheme 一起换肤。
 * @returns {string} 当前主题 id，创建编辑器时作为 theme 传入
 */
export function ensureTheme() {
  if (!themeReady) {
    applyMonacoTheme()
    if (typeof MutationObserver !== 'undefined' && typeof document !== 'undefined') {
      themeObserver = new MutationObserver(() => applyMonacoTheme())
      themeObserver.observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme'] })
    }
    themeReady = true
  }
  return activeThemeId()
}

const LANG_MODULES = {
  javascript: () => import('monaco-editor/languages/definitions/javascript/register.js'),
  typescript: () => import('monaco-editor/languages/definitions/typescript/register.js'),
  json: () => import('monaco-editor/languages/features/json/register.js'),
  html: () => import('monaco-editor/languages/definitions/html/register.js'),
  xml: () => import('monaco-editor/languages/definitions/xml/register.js'),
  css: () => import('monaco-editor/languages/definitions/css/register.js'),
  scss: () => import('monaco-editor/languages/definitions/scss/register.js'),
  less: () => import('monaco-editor/languages/definitions/less/register.js'),
  markdown: () => import('monaco-editor/languages/definitions/markdown/register.js'),
  python: () => import('monaco-editor/languages/definitions/python/register.js'),
  java: () => import('monaco-editor/languages/definitions/java/register.js'),
  kotlin: () => import('monaco-editor/languages/definitions/kotlin/register.js'),
  go: () => import('monaco-editor/languages/definitions/go/register.js'),
  rust: () => import('monaco-editor/languages/definitions/rust/register.js'),
  ruby: () => import('monaco-editor/languages/definitions/ruby/register.js'),
  php: () => import('monaco-editor/languages/definitions/php/register.js'),
  cpp: () => import('monaco-editor/languages/definitions/cpp/register.js'),
  csharp: () => import('monaco-editor/languages/definitions/csharp/register.js'),
  shell: () => import('monaco-editor/languages/definitions/shell/register.js'),
  powershell: () => import('monaco-editor/languages/definitions/powershell/register.js'),
  bat: () => import('monaco-editor/languages/definitions/bat/register.js'),
  sql: () => import('monaco-editor/languages/definitions/sql/register.js'),
  yaml: () => import('monaco-editor/languages/definitions/yaml/register.js'),
  ini: () => import('monaco-editor/languages/definitions/ini/register.js'),
  dockerfile: () => import('monaco-editor/languages/definitions/dockerfile/register.js'),
  proto: () => import('monaco-editor/languages/definitions/protobuf/register.js'),
  lua: () => import('monaco-editor/languages/definitions/lua/register.js'),
  r: () => import('monaco-editor/languages/definitions/r/register.js'),
  swift: () => import('monaco-editor/languages/definitions/swift/register.js'),
  scala: () => import('monaco-editor/languages/definitions/scala/register.js'),
  graphql: () => import('monaco-editor/languages/definitions/graphql/register.js'),
  hcl: () => import('monaco-editor/languages/definitions/hcl/register.js'),
  perl: () => import('monaco-editor/languages/definitions/perl/register.js'),
  dart: () => import('monaco-editor/languages/definitions/dart/register.js'),
  clojure: () => import('monaco-editor/languages/definitions/clojure/register.js'),
  elixir: () => import('monaco-editor/languages/definitions/elixir/register.js')
}

const loading = new Map()

/** 按 Monaco 语言 id 注册定义；未收录 / plaintext 直接跳过，由调用方按纯文本创建 */
export function ensureLanguage(id) {
  if (!id || id === 'plaintext' || !LANG_MODULES[id]) return Promise.resolve()
  if (loading.has(id)) return loading.get(id)
  const p = LANG_MODULES[id]().catch((e) => {
    loading.delete(id)
    throw e
  })
  loading.set(id, p)
  return p
}

export { monaco }
