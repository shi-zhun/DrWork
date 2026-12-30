<template>
  <el-drawer
    :model-value="modelValue"
    title="完整内容"
    size="min(760px, 94vw)"
    append-to-body
    @update:model-value="(v) => emit('update:modelValue', v)"
  >
    <div class="mr">
      <div class="mr-tools">
        <div class="mr-fs">
          <button type="button" :disabled="fontSize <= 13" aria-label="减小字号" @click="changeSize(-1)">A-</button>
          <span class="mr-fs-val">{{ fontSize }}px</span>
          <button type="button" :disabled="fontSize >= 19" aria-label="增大字号" @click="changeSize(1)">A+</button>
        </div>
        <button class="mr-copy" type="button" @click="copyRaw">{{ copied ? '已复制' : '复制 Markdown' }}</button>
      </div>

      <nav v-if="toc.length > 1" class="mr-toc" aria-label="目录">
        <button
          v-for="h in toc"
          :key="h.id"
          class="mr-toc-item"
          :class="'lv-' + h.level"
          type="button"
          @click="scrollTo(h.id)"
        >
          {{ h.text }}
        </button>
      </nav>

      <div ref="articleEl" class="msg-bubble mr-article" :style="{ fontSize: fontSize + 'px' }" v-html="html" />
    </div>
  </el-drawer>
</template>

<script setup>
import { computed, onBeforeUnmount, ref } from 'vue'
import { useMarkdown } from '@/composables/useMarkdown'
import { copyText } from '@/composables/useCodeBlock'

const props = defineProps({
  modelValue: { type: Boolean, default: false },
  content: { type: String, default: '' }
})
const emit = defineEmits(['update:modelValue'])

const { renderMarkdown } = useMarkdown()
const fontSize = ref(15)
const copied = ref(false)
const articleEl = ref(null)
let copyTimer = null

/**
 * 渲染后的 Markdown + 标题 id: 标题用于抽屉顶部的目录按钮。
 * 只认 h1~h3; 没有标题的短内容不显示目录区。
 */
const rendered = computed(() => {
  const raw = renderMarkdown(props.content || '')
  const toc = []
  let seq = 0
  const html = raw.replace(/<h([1-3])>([\s\S]*?)<\/h\1>/g, (match, level, inner) => {
    const id = `reader-h-${++seq}`
    const text = inner.replace(/<[^>]+>/g, '').trim()
    if (text) toc.push({ id, text, level: Number(level) })
    return `<h${level} id="${id}">${inner}</h${level}>`
  })
  return { html, toc }
})
const html = computed(() => rendered.value.html)
const toc = computed(() => rendered.value.toc)

function changeSize(delta) {
  fontSize.value = Math.min(19, Math.max(13, fontSize.value + delta))
}

async function copyRaw() {
  const ok = await copyText(props.content || '')
  if (!ok) return
  copied.value = true
  clearTimeout(copyTimer)
  copyTimer = setTimeout(() => { copied.value = false }, 1500)
}

function scrollTo(id) {
  articleEl.value?.querySelector(`#${id}`)?.scrollIntoView({ behavior: 'smooth', block: 'start' })
}

onBeforeUnmount(() => clearTimeout(copyTimer))
</script>

<!-- 与消息气泡共用正文样式(表格/代码块/引用), 让阅读抽屉和正文是同一套排版 -->
<style scoped src="@/styles/bubble.css"></style>

<style scoped>
.mr { display: flex; flex-direction: column; gap: 10px; }
.mr-tools { display: flex; align-items: center; justify-content: space-between; gap: 10px; flex-wrap: wrap; }
.mr-fs { display: inline-flex; align-items: center; gap: 6px; }
.mr-fs button,
.mr-copy {
  border: 1px solid var(--dcdr-border);
  border-radius: 8px;
  padding: 3px 9px;
  background: transparent;
  color: var(--dcdr-text-2);
  font-family: inherit;
  font-size: var(--dcdr-fs-2xs);
  cursor: pointer;
}
.mr-fs button:hover:not(:disabled),
.mr-copy:hover { color: var(--dcdr-accent); border-color: var(--dcdr-accent-line); }
.mr-fs button:disabled { opacity: 0.45; cursor: default; }
.mr-fs-val { min-width: 38px; text-align: center; font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
.mr-toc { display: flex; flex-wrap: wrap; gap: 6px; padding-bottom: 10px; border-bottom: 1px solid var(--dcdr-border); }
.mr-toc-item {
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-pill);
  padding: 2px 10px;
  background: transparent;
  color: var(--dcdr-text-2);
  font-family: inherit;
  font-size: var(--dcdr-fs-2xs);
  cursor: pointer;
}
.mr-toc-item:hover { color: var(--dcdr-accent); border-color: var(--dcdr-accent-line); background: var(--dcdr-accent-wash); }
.mr-toc-item.lv-3 { opacity: 0.82; }
.mr-article { margin: 0; max-width: none; line-height: var(--dcdr-lh-relaxed); }
</style>
