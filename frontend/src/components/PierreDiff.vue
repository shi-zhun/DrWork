<template>
  <div class="pd" :class="{ 'pd-compact': compact }">
    <div ref="mountEl" class="pd-mount"></div>
    <div v-if="trailingSkip" class="pd-skip">{{ trailingSkipLabel }}</div>
    <div v-if="error" class="pd-error" role="status">{{ error }}</div>
  </div>
</template>

<script setup>
/**
 * @pierre/diffs 的统一封装。
 *
 * <p>库本体（Shiki 语法高亮 + 虚拟化 diff 渲染）只在组件挂载后动态 import，
 * 不进 ChatView / 产物面板的初始 chunk；解析失败或渲染异常时给一行明确提示，
 * 由外层 ArtifactDiff 用旧表格降级（旧版后端文本 diff 不会走到这里）。
 *
 * <p>配色不写死：注册一个「CSS 变量主题」，所有 token / 增删底色 / 行号色
 * 都读 .pd 上从 --dcdr-codeview-* / --dcdr-diff-* 令牌映射来的 --diffs-* 变量，
 * 这些令牌随 <html data-theme> 切换深浅，组件监听属性变化重算 color-scheme。
 */
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { buildUnifiedPatch } from '@/utils/diffPatch'

const props = defineProps({
  /** 后端结构化行：{ type, oldNo, newNo, text, skipped } */
  lines: { type: Array, default: () => [] },
  path: { type: String, default: '' },
  /** inline = 单列 unified；side = 左右并排 split */
  mode: { type: String, default: 'inline' },
  /** scroll = 长行横向滚动；wrap = 自动换行 */
  overflow: { type: String, default: 'scroll' },
  /** 聊天里的内联小 diff：字号小一档、行距更紧 */
  compact: { type: Boolean, default: false }
})

const emit = defineEmits(['error'])

const THEME_NAME = 'dcdr-code-variables'

const ZH_MESSAGES = {
  unmodifiedLines: '{count, plural, other {未修改 # 行}}',
  unknownUnmodifiedLines: '还有更多未修改内容',
  loadingUnchangedLines: '正在加载未修改行…',
  failedToLoadUnchangedLines: '未修改行加载失败',
  expandAll: '全部展开',
  expandLine: '展开整行',
  noNewlineAtEndOfFile: '文件末尾没有换行',
  searchPlaceholder: '搜索',
  noSearchResults: '0/0',
  searching: '搜索中…',
  closeSearch: '关闭搜索'
}

const mountEl = ref(null)
const error = ref('')
let lib = null
let fileDiff = null
let disposed = false
let renderToken = 0
let libLoading = null
let themeObserver = null

function currentThemeType() {
  if (typeof document === 'undefined') return 'dark'
  return document.documentElement.getAttribute('data-theme') === 'light' ? 'light' : 'dark'
}

const themeType = ref(currentThemeType())

async function loadLib() {
  if (lib) return lib
  if (!libLoading) {
    libLoading = import('@pierre/diffs')
      .then((m) => {
        m.registerCustomCSSVariableTheme(THEME_NAME, {}, false)
        m.i18n.set({ locale: 'zh-CN', messages: ZH_MESSAGES })
        return m
      })
      .catch((e) => {
        libLoading = null
        throw e
      })
  }
  lib = await libLoading
  return lib
}

function options() {
  const light = themeType.value === 'light'
  return {
    theme: THEME_NAME,
    themeType: themeType.value,
    // 自定义 CSS 变量主题的 type 固定为 dark，库会用 dark 分支算 light-dark()；
    // 浅色下用 unsafeCSS（@layer unsafe 优先级最高）把 color-scheme 拉回 light
    unsafeCSS: light ? ':host { color-scheme: light; }' : ':host { color-scheme: dark; }',
    diffStyle: props.mode === 'side' ? 'split' : 'unified',
    hunkSeparators: 'line-info-basic',
    disableFileHeader: true,
    overflow: props.overflow,
    disableErrorHandling: true
  }
}

async function render() {
  const token = ++renderToken
  const patch = buildUnifiedPatch(props.lines || [], props.path || '')
  if (!patch) {
    error.value = ''
    return
  }
  error.value = ''
  try {
    const m = await loadLib()
    if (disposed || token !== renderToken || !mountEl.value) return
    // parsePatchFiles 返回 ParsedPatch[]（每个元素含 files[]），不是单个对象
    const parsed = m.parsePatchFiles(patch)
    const parsedFile = Array.isArray(parsed) ? parsed[0]?.files?.[0] : parsed?.files?.[0]
    if (!parsedFile) {
      error.value = '差异内容解析失败'
      emit('error')
      return
    }
    if (!fileDiff) fileDiff = new m.FileDiff(options())
    else fileDiff.setOptions(options())
    fileDiff.render({
      fileDiff: parsedFile,
      containerWrapper: mountEl.value,
      forceRender: true
    })
  } catch (e) {
    if (disposed || token !== renderToken) return
    console.error('[PierreDiff] 渲染差异失败', e)
    error.value = '差异渲染失败'
    try {
      fileDiff?.cleanUp()
    } catch {
      // 清理失败不覆盖上面的错误提示
    }
    fileDiff = null
    emit('error')
  }
}

/**
 * 尾部被折叠的未改动行：hunk 之间的空档和首部空档由库根据 hunk 头算出来，
 * 但文件末尾没有被后续 hunk 锚定（partial diff 不知道文件总行数），库不会画尾部折叠条。
 * 这里把尾部 skip 行单独补出来，保持与旧表格"这里还有 N 行没显示"的语义一致。
 */
const trailingSkip = computed(() => {
  const rows = Array.isArray(props.lines) ? props.lines : []
  let tail = rows.length
  while (tail > 0 && rows[tail - 1]?.type === 'skip') tail--
  if (tail === rows.length) return null
  let count = 0
  let from = 0
  for (const l of rows.slice(tail)) {
    const n = Math.max(0, Number(l?.skipped) || 0)
    if (!n) continue
    if (!from) from = Math.max(1, Number(l.oldNo) || 1)
    count += n
  }
  return count ? { count, from } : null
})

const trailingSkipLabel = computed(() => {
  const info = trailingSkip.value
  if (!info) return ''
  const to = info.from + info.count - 1
  const range = info.count > 1 ? `第 ${info.from}–${to} 行` : `第 ${info.from} 行`
  return `⋯ 未修改 ${info.count} 行（${range}）`
})

const sourceKey = computed(() => [props.lines, props.path, props.mode, props.overflow])
watch(sourceKey, render)

onMounted(() => {
  render()
  if (typeof MutationObserver !== 'undefined' && typeof document !== 'undefined') {
    themeObserver = new MutationObserver(() => {
      const next = currentThemeType()
      if (next === themeType.value) return
      themeType.value = next
      render()
    })
    themeObserver.observe(document.documentElement, { attributes: true, attributeFilter: ['data-theme'] })
  }
})

onBeforeUnmount(() => {
  disposed = true
  renderToken++
  themeObserver?.disconnect()
  themeObserver = null
  try {
    fileDiff?.cleanUp()
  } catch {
    // 卸载期清理异常无需打扰用户
  }
  fileDiff = null
})
</script>

<style scoped>
.pd {
  position: relative;
  width: 100%;
  background: var(--dcdr-codeview-bg);
  color: var(--dcdr-codeview-fg);
  /* --diffs-* 是 @pierre/diffs 的变量主题接口：全部映射到 --dcdr-* 令牌，
     shadow DOM 内的样式会继承这些自定义属性；令牌随 data-theme 变，无需重建主题对象 */
  --diffs-foreground: var(--dcdr-codeview-fg);
  --diffs-background: var(--dcdr-codeview-bg);
  --diffs-ansi-green: var(--dcdr-diff-add-fg);
  --diffs-ansi-red: var(--dcdr-diff-del-fg);
  --diffs-ansi-blue: var(--dcdr-accent);
  --diffs-ansi-cyan: var(--dcdr-codeview-syn-link);
  --diffs-ansi-yellow: var(--dcdr-codeview-syn-constant);
  --diffs-ansi-magenta: var(--dcdr-codeview-syn-keyword);
  --diffs-token-comment: var(--dcdr-codeview-syn-comment);
  --diffs-token-string: var(--dcdr-codeview-syn-string);
  --diffs-token-string-expression: var(--dcdr-codeview-syn-string);
  --diffs-token-keyword: var(--dcdr-codeview-syn-keyword);
  --diffs-token-constant: var(--dcdr-codeview-syn-constant);
  --diffs-token-parameter: var(--dcdr-codeview-syn-parameter);
  --diffs-token-function: var(--dcdr-codeview-syn-function);
  --diffs-token-punctuation: var(--dcdr-codeview-dim);
  --diffs-token-link: var(--dcdr-codeview-syn-link);
  --diffs-token-inserted: var(--dcdr-diff-add-fg);
  --diffs-token-deleted: var(--dcdr-diff-del-fg);
  --diffs-token-changed: var(--dcdr-codeview-syn-constant);
  --diffs-bg-addition-override: var(--dcdr-diff-add-bg);
  --diffs-bg-deletion-override: var(--dcdr-diff-del-bg);
  --diffs-bg-context-override: var(--dcdr-codeview-bg);
  --diffs-bg-buffer-override: var(--dcdr-codeview-bg);
  --diffs-bg-separator-override: var(--dcdr-codeview-bar);
  --diffs-fg-number-override: var(--dcdr-codeview-dim);
  --diffs-bg-selection-override: var(--dcdr-codeview-selection);
  --diffs-font-family: var(--dcdr-font-mono);
  --diffs-font-size: var(--dcdr-fs-xs);
  --diffs-line-height: 1.65;
  --diffs-gap-block: 6px;
  --diffs-gap-inline: 8px;
}

.pd-compact {
  --diffs-font-size: var(--dcdr-fs-2xs);
  --diffs-line-height: 1.6;
}

.pd-mount {
  display: block;
  width: 100%;
  overflow-x: auto;
}

.pd-mount :deep(diffs-container) {
  display: block;
  width: 100%;
}

.pd-skip {
  padding: 4px 10px;
  text-align: center;
  font-family: var(--dcdr-font-mono);
  font-size: var(--dcdr-fs-2xs);
  color: var(--dcdr-codeview-dim);
  background: var(--dcdr-codeview-bar);
  border-top: 1px solid var(--dcdr-codeview-border);
  border-bottom: 1px solid var(--dcdr-codeview-border);
}

.pd-error {
  padding: 8px 12px;
  font-size: var(--dcdr-fs-2xs);
  color: var(--dcdr-diff-del-fg);
  border-top: 1px solid var(--dcdr-codeview-border);
}
</style>
