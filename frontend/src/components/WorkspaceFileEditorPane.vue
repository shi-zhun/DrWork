<template>
  <div class="wf-editor-pane">
    <header class="wf-head">
      <div class="wf-title">
        <span class="wf-path" :title="path">{{ path }}</span>
      </div>
      <div class="wf-actions">
        <button
          v-if="file && !file.binary && !loading && !error"
          class="wf-icon"
          type="button"
          :title="copied ? '已复制' : '复制内容'"
          :aria-label="copied ? '已复制' : '复制内容'"
          @click="copyContent"
        >
          <svg v-if="copied" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"
               stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <path d="M5 12.5l4.2 4.2L19 7" />
          </svg>
          <svg v-else viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6"
               stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <rect x="8.5" y="8.5" width="10.5" height="11" rx="2" />
            <path d="M15.5 8.5V6.2C15.5 5.3 14.8 4.5 13.9 4.5H6.1C5.2 4.5 4.5 5.3 4.5 6.2V15.4C4.5 16.3 5.2 17 6.1 17H8.5" />
          </svg>
        </button>
        <button class="wf-icon" type="button" title="在新窗口打开" aria-label="在新窗口打开"
                @click="openInNewWindow">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6"
               stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <path d="M14 4h6v6" /><path d="M20 4l-9 9" /><path d="M18 13v6H5V6h6" />
          </svg>
        </button>
        <button class="wf-icon" type="button" title="打开文件所在文件夹" aria-label="打开文件所在文件夹"
                @click="revealInFolder">
          <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6"
               stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
            <path d="M3.6 7.4C3.6 6.2 4.6 5.2 5.8 5.2H9.4L11.2 7.2H18.2C19.4 7.2 20.4 8.2 20.4 9.4V17.4C20.4 18.6 19.4 19.6 18.2 19.6H5.8C4.6 19.6 3.6 18.6 3.6 17.4V7.4Z" />
          </svg>
        </button>
      </div>
    </header>

    <div class="wf-body">
      <div v-if="loading" class="wf-state">读取中…</div>

      <div v-else-if="error" class="wf-state wf-error">
        <p>{{ error }}</p>
        <button v-if="canRetry" class="wf-btn" type="button" @click="load">重试</button>
      </div>

      <div v-else-if="file && file.binary" class="wf-state">
        <p>这是二进制文件，无法作为文本显示。可用上方按钮在新窗口打开或打开所在文件夹。</p>
      </div>

      <div v-else-if="file && !file.text" class="wf-state">
        <p>这个文件是空的（0 字节）。</p>
      </div>

      <template v-else-if="file">
        <div v-if="file.truncated" class="wf-warn">
          内容过长，仅显示前 {{ fmtNumber((file.text || '').length) }} 个字符
        </div>
        <div class="wf-editor">
          <MonacoCodeViewer :text="file.text || ''" :path="path" :line="line" height="100%" />
        </div>
      </template>
    </div>

    <footer v-if="file && !loading && !error" class="wf-foot">{{ metaText }}</footer>
  </div>
</template>

<script setup>
/**
 * 整文件侧栏里的单文件查看区：路径头 + 只读 Monaco + 读取/错误/二进制/空文件态 + 底栏信息。
 * 由 WorkspaceFileSidebar 按当前页签传入 path / line；切换页签即换 path 重新读取。
 */
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import MonacoCodeViewer from '@/components/MonacoCodeViewer.vue'
import { readWorkspaceFile } from '@/api/workspaces'
import { useArtifactFileActions } from '@/composables/useArtifactFileActions'
import { copyText } from '@/composables/useCodeBlock'
import { fileNameOf } from '@/utils/artifact'
import { classifyReadError } from '@/utils/fileReadError'
import { fmtBytes, fmtNumber } from '@/utils/format'

const props = defineProps({
  workspaceId: { type: String, default: '' },
  path: { type: String, default: '' },
  /** 打开后定位的行号（1-based）；0 表示文件头 */
  line: { type: Number, default: 0 }
})

const loading = ref(false)
const error = ref('')
const errorKind = ref('')
const file = ref(null)
const copied = ref(false)
let serial = 0
let copyTimer = null

const fileName = computed(() => fileNameOf(props.path))
const canRetry = computed(() => ['notFound', 'denied', 'failed'].includes(errorKind.value))

const metaText = computed(() => {
  const f = file.value
  if (!f) return ''
  if (f.binary) return '二进制文件 · 只读'
  const lines = (f.text || '').split('\n').length
  const parts = [`共 ${fmtNumber(lines)} 行`]
  if (f.size) parts.push(fmtBytes(f.size))
  parts.push('只读')
  return parts.join(' · ')
})

async function load() {
  if (!props.workspaceId || !props.path) return
  const mine = ++serial
  loading.value = true
  error.value = ''
  errorKind.value = ''
  file.value = null
  copied.value = false
  try {
    const view = await readWorkspaceFile(props.workspaceId, props.path)
    if (mine !== serial) return
    file.value = view || { path: props.path, size: 0, binary: false, truncated: false, text: '' }
  } catch (e) {
    if (mine !== serial) return
    const c = classifyReadError(e)
    errorKind.value = c.kind
    error.value = c.text
  } finally {
    if (mine === serial) loading.value = false
  }
}

async function copyContent() {
  if (!file.value || file.value.binary || file.value.text == null) return
  const ok = await copyText(file.value.text)
  if (!ok) {
    ElMessage.error('复制失败，请手动选择正文')
    return
  }
  copied.value = true
  clearTimeout(copyTimer)
  copyTimer = setTimeout(() => { copied.value = false }, 1600)
}

const { openInNewWindow, revealInFolder } = useArtifactFileActions(() => {
  if (!props.workspaceId || !props.path) return null
  return {
    item: { name: fileName.value },
    workspaceId: props.workspaceId,
    path: props.path
  }
})

watch(() => [props.workspaceId, props.path], load, { immediate: true })

onBeforeUnmount(() => {
  serial++
  clearTimeout(copyTimer)
})
</script>

<style scoped>
.wf-editor-pane {
  flex: 1;
  min-width: 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
}

.wf-head {
  flex: none;
  display: flex;
  align-items: center;
  gap: 10px;
  min-height: 40px;
  padding: 4px 10px 4px 14px;
  background: var(--dcdr-surface);
  border-bottom: 1px solid var(--dcdr-border);
}

.wf-title { flex: 1; min-width: 0; }

.wf-path {
  display: block;
  font-family: var(--dcdr-font-mono);
  font-size: var(--dcdr-fs-xs);
  color: var(--dcdr-text-2);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.wf-actions { flex: none; display: inline-flex; gap: 2px; }

.wf-icon {
  width: 28px;
  height: 28px;
  display: grid;
  place-items: center;
  border: 1px solid transparent;
  border-radius: 7px;
  background: transparent;
  color: var(--dcdr-text-2);
  cursor: pointer;
  transition: color var(--dcdr-dur) var(--dcdr-ease),
    background-color var(--dcdr-dur) var(--dcdr-ease),
    border-color var(--dcdr-dur) var(--dcdr-ease);
}

.wf-icon:hover {
  color: var(--dcdr-text-1);
  background: var(--dcdr-hover);
  border-color: var(--dcdr-border);
}

.wf-icon svg { width: 15px; height: 15px; }

.wf-body {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  background: var(--dcdr-codeview-bg);
}

.wf-editor { flex: 1; min-height: 0; }

.wf-state {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 12px;
  padding: 32px;
  text-align: center;
  font-size: var(--dcdr-fs-sm);
  line-height: 1.7;
  color: var(--dcdr-text-3);
  background: var(--dcdr-bg-subtle);
}

.wf-state p { margin: 0; max-width: 360px; }
.wf-error { color: var(--dcdr-danger); }

.wf-btn {
  height: 30px;
  padding: 0 14px;
  border: 1px solid var(--dcdr-accent-line);
  border-radius: 8px;
  background: var(--dcdr-accent-wash);
  color: var(--dcdr-accent);
  font-size: var(--dcdr-fs-sm);
  font-family: inherit;
  cursor: pointer;
}

.wf-btn:hover { background: var(--dcdr-active); }

.wf-warn {
  flex: none;
  padding: 6px 14px;
  font-size: var(--dcdr-fs-2xs);
  color: var(--dcdr-warning);
  background: var(--dcdr-codeview-bar);
  border-bottom: 1px solid var(--dcdr-codeview-border);
}

.wf-foot {
  flex: none;
  padding: 8px 16px;
  border-top: 1px solid var(--dcdr-border);
  background: var(--dcdr-surface-faint);
  font-size: var(--dcdr-fs-2xs);
  color: var(--dcdr-text-3);
}
</style>
