<template>
  <!-- 截断提示不在这里写了：它属于"正文下方"的公共底栏（ArtifactFoot），
       放在滚动内容末尾的话，用户要先滚过 2000 行才知道自己看到的不是全文 -->
  <div class="at-wrap">
    <MonacoCodeViewer
      v-if="!fallback"
      class="at-editor"
      :text="visibleText"
      :path="path"
      height="clamp(300px, 68vh, 660px)"
      @error="fallback = true"
    />
    <!-- Monaco 分片加载失败 / 初始化异常时的降级：沿用原 highlight.js 面板，至少还能读全文 -->
    <div v-else class="at-body">
      <div class="at-gutter" aria-hidden="true">
        <span v-for="n in lineCount" :key="n">{{ n }}</span>
      </div>
      <pre class="at-code"><code v-html="html"></code></pre>
    </div>
  </div>
</template>

<script>
/**
 * 降级高亮依赖：语言注册发生在 useMarkdown 模块加载时（它已在主包里，MessageBubble 用到）。
 * 这里 import 同一个 core 实例即可复用那些注册；<b>拿不到语言就降级成纯文本</b>，
 * 不能因为一个 `.gradle` 文件就让整个预览空白。
 */
import hljs from 'highlight.js/lib/core'
</script>

<script setup>
import { computed, defineAsyncComponent, ref } from 'vue'
import { extOf, MAX_PREVIEW_LINES } from '@/utils/artifact'

const props = defineProps({
  text: { type: String, default: '' },
  path: { type: String, default: '' }
})

/** 降级开关：Monaco 加载/初始化失败时改用 highlight.js 的静态代码块 */
const fallback = ref(false)
const MonacoCodeViewer = defineAsyncComponent({
  loader: () => import('@/components/MonacoCodeViewer.vue'),
  onError(_error, _retry, fail) {
    fallback.value = true
    fail()
  }
})

const allLines = computed(() => String(props.text || '').split('\n'))
const cut = computed(() => allLines.value.length > MAX_PREVIEW_LINES)
const visible = computed(() =>
  cut.value ? allLines.value.slice(0, MAX_PREVIEW_LINES) : allLines.value
)
const visibleText = computed(() => visible.value.join('\n'))
const lineCount = computed(() => visible.value.length)

/** 扩展名 → highlight.js 语言名。只登记有歧义的几个，其余同名 */
const LANG_ALIAS = {
  py: 'python', js: 'javascript', mjs: 'javascript', cjs: 'javascript',
  ts: 'typescript', jsx: 'javascript', tsx: 'typescript',
  sh: 'bash', yml: 'yaml', htm: 'xml', vue: 'xml', svg: 'xml'
}

const html = computed(() => {
  const text = visibleText.value
  const ext = extOf(props.path)
  const lang = LANG_ALIAS[ext] || ext
  if (lang && hljs.getLanguage(lang)) {
    try {
      return hljs.highlight(text, { language: lang, ignoreIllegals: true }).value
    } catch (e) {
      // 高亮失败不能挡住阅读，退到纯文本
    }
  }
  return escapeHtml(text)
})

function escapeHtml(s) {
  return s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
}
</script>

<style scoped>
.at-wrap {
  display: flex;
  flex-direction: column;
  /* 外层跟随主题（Monaco 正常路径）；Monaco 加载失败时的静态降级块由 .at-body 自己保持深底 */
  background: var(--dcdr-codeview-bg);
  color: var(--dcdr-codeview-fg);
  min-height: 100%;
}

.at-editor {
  flex: 1 0 auto;
}

/* 降级块用 atom-one-dark 的 hljs 配色，背景必须仍是深色，否则浅色主题下彩字压白底不可读 */
.at-body {
  display: flex;
  flex: 1;
  min-height: 0;
  background: var(--dcdr-code-bg);
  color: var(--dcdr-code-fg);
}

.at-gutter {
  flex: 0 0 46px;
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  padding: 14px 8px 24px 0;
  color: var(--dcdr-code-dim);
  font-family: var(--dcdr-font-mono);
  font-size: var(--dcdr-fs-xs);
  line-height: 1.75;
  user-select: none;
  border-right: 1px solid var(--dcdr-code-border);
}

.at-code {
  flex: 1;
  margin: 0;
  padding: 14px 18px 24px;
  overflow: auto;
  font-family: var(--dcdr-font-mono);
  font-size: var(--dcdr-fs-xs);
  line-height: 1.75;
  white-space: pre;
}

.at-code code { font-family: inherit; }
</style>
