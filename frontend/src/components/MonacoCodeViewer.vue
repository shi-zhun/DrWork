<template>
  <div class="mc" :style="{ height }">
    <div ref="hostEl" class="mc-host"></div>
    <div v-if="loading" class="mc-state">正在准备代码查看器…</div>
    <div v-else-if="error" class="mc-state mc-error" role="status">{{ error }}</div>
  </div>
</template>

<script setup>
/**
 * 只读代码查看器（Monaco Editor，按需加载）。
 *
 * <p>Monaco 只在真正要显示文件时才动态 import（见 utils/monaco.js），未打开文件/未用到代码预览的
 * 页面不会下载它；语法高亮语言也按文件扩展名逐个注册，不把 84 种语言塞进一个 chunk。
 * 读文件出错、语言包下载失败或 Monaco 初始化失败时 emit('error')，调用方可以降级到纯文本。
 */
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { monacoLanguageOf } from '@/utils/codeLang'

const props = defineProps({
  text: { type: String, default: '' },
  path: { type: String, default: '' },
  /** 打开后定位到第几行（1-based）；0 / 空表示从文件头开始 */
  line: { type: Number, default: 0 },
  /** 容器高度，默认撑满父容器（父级需有确定高度） */
  height: { type: String, default: '100%' }
})

const emit = defineEmits(['ready', 'error'])

const hostEl = ref(null)
const loading = ref(true)
const error = ref('')

let monaco = null
let monacoThemeId = 'dcdr-code-dark'
let editor = null
let model = null
let decorations = null
let disposed = false
let initToken = 0

function cssVar(name, fallback) {
  const v = getComputedStyle(document.documentElement).getPropertyValue(name).trim()
  return v || fallback
}

function buildOptions(modelRef, themeId) {
  const fontSize = parseFloat(cssVar('--dcdr-fs-xs', '13')) || 13
  return {
    model: modelRef,
    theme: themeId,
    readOnly: true,
    domReadOnly: true,
    automaticLayout: true,
    fontFamily: cssVar('--dcdr-font-mono', 'monospace'),
    fontSize,
    lineHeight: Math.round(fontSize * 1.65),
    tabSize: 2,
    minimap: { enabled: false },
    scrollBeyondLastLine: false,
    renderLineHighlight: 'none',
    lineNumbersMinChars: 3,
    lineDecorationsWidth: 10,
    padding: { top: 12, bottom: 18 },
    overviewRulerLanes: 0,
    hideCursorInOverviewRuler: true,
    scrollbar: { verticalScrollbarSize: 10, horizontalScrollbarSize: 10, useShadows: false },
    wordWrap: 'off',
    wrappingIndent: 'none',
    glyphMargin: false,
    folding: true,
    showFoldingControls: 'mouseover',
    contextmenu: true,
    links: true,
    smoothScrolling: false,
    cursorBlinking: 'solid',
    guides: { indentation: true, bracketPairs: false, highlightActiveIndentation: false },
    stickyScroll: { enabled: false },
    quickSuggestions: false,
    suggestOnTriggerCharacters: false,
    parameterHints: { enabled: false },
    inlineSuggest: { enabled: false },
    occurrencesHighlight: 'off',
    selectionHighlight: false,
    renderWhitespace: 'none',
    accessibilitySupport: 'auto',
    ariaLabel: props.path ? `${props.path} 文件内容（只读）` : '文件内容（只读）'
  }
}

async function resolveLanguage() {
  const mod = await import('@/utils/monaco')
  if (disposed) return 'plaintext'
  monaco = mod.monaco
  // ensureTheme 同时负责把 <html data-theme> 切换同步到 Monaco 主题
  monacoThemeId = mod.ensureTheme()
  const lang = monacoLanguageOf(props.path)
  try {
    await mod.ensureLanguage(lang)
    return lang
  } catch (e) {
    // 语言包下载失败只影响高亮，文件原文仍然可看
    console.warn('[MonacoCodeViewer] 语言定义加载失败，降级为纯文本', e)
    return 'plaintext'
  }
}

function decorateTarget() {
  decorations?.clear()
  decorations = null
  const line = Number(props.line)
  if (!editor || !monaco || !model || !(line > 0)) return
  const target = Math.min(Math.max(1, Math.trunc(line)), model.getLineCount())
  decorations = editor.createDecorationsCollection([
    {
      range: new monaco.Range(target, 1, target, 1),
      options: { isWholeLine: true, className: 'mc-target-line' }
    }
  ])
}

function revealTarget() {
  if (!editor || !monaco || !model) return
  const line = Number(props.line)
  if (!(line > 0)) return
  const target = Math.min(Math.max(1, Math.trunc(line)), model.getLineCount())
  const run = () => {
    if (disposed || !editor) return
    editor.revealLineInCenter(target, monaco.editor.ScrollType.Immediate)
    decorateTarget()
  }
  requestAnimationFrame(run)
}

async function init() {
  const token = ++initToken
  loading.value = true
  error.value = ''
  try {
    const lang = await resolveLanguage()
    if (disposed || token !== initToken || !hostEl.value) return
    model = monaco.editor.createModel(props.text || '', lang)
    editor = monaco.editor.create(hostEl.value, buildOptions(model, monacoThemeId))
    loading.value = false
    emit('ready')
    revealTarget()
  } catch (e) {
    if (disposed || token !== initToken) return
    console.error('[MonacoCodeViewer] 初始化失败', e)
    loading.value = false
    error.value = '代码查看器加载失败，暂时无法显示高亮'
    emit('error')
  }
}

watch(
  () => props.text,
  (next) => {
    if (!model) return
    const value = next ?? ''
    if (model.getValue() !== value) {
      model.setValue(value)
      revealTarget()
    }
  }
)

watch(
  () => props.path,
  async () => {
    if (!monaco || !model) return
    try {
      const mod = await import('@/utils/monaco')
      const lang = monacoLanguageOf(props.path)
      await mod.ensureLanguage(lang)
      if (!disposed && model && monaco) monaco.editor.setModelLanguage(model, lang)
    } catch {
      // 语言包失败时保持当前语言/纯文本
    }
    revealTarget()
  }
)

watch(
  () => props.line,
  () => revealTarget()
)

onMounted(init)

onBeforeUnmount(() => {
  disposed = true
  initToken++
  decorations?.clear()
  decorations = null
  editor?.dispose()
  editor = null
  model?.dispose()
  model = null
})
</script>

<style scoped>
.mc {
  position: relative;
  width: 100%;
  min-height: 220px;
  overflow: hidden;
  background: var(--dcdr-codeview-bg);
  color: var(--dcdr-codeview-fg);
}

.mc-host {
  position: absolute;
  inset: 0;
}

.mc-state {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 20px;
  text-align: center;
  font-size: var(--dcdr-fs-xs);
  color: var(--dcdr-codeview-dim);
  background: var(--dcdr-codeview-bg);
}

.mc-error {
  color: var(--dcdr-diff-del-fg);
}

/* Monaco 的当前行高亮由装饰器写入，节点在编辑器内部、没有本组件 scope id，需 :deep 命中 */
.mc :deep(.mc-target-line) {
  background: color-mix(in srgb, var(--dcdr-accent) 22%, transparent);
}
</style>
