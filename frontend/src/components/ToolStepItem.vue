<template>
  <div class="tt-tool" :class="seg.status">
    <button class="tt-tool-row" type="button" :aria-expanded="open" @click="toggle">
      <span class="tt-tool-icon">
        <FileTypeIcon v-if="fileIcon" :spec="fileIcon" />
        <svg v-else viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">
          <path v-for="(d, k) in info.icon" :key="k" :d="d" />
        </svg>
      </span>
      <span class="tt-tool-label">{{ info.label }}</span>
      <span v-if="info.target" class="tt-tool-target" :title="info.target">{{ info.target }}</span>
      <span v-if="locator" class="tt-tool-locator" :title="locator">{{ locator }}</span>
      <span v-if="exec" class="tt-exec" :class="{ bad: !exec.ok }">{{ exec.text }}</span>
      <span class="tt-tool-right">
        <span v-if="seg.ms != null" class="tt-tool-cost">{{ fmtDuration(seg.ms) }}</span>
        <span v-if="status === 'running'" class="tt-spin small"></span>
        <svg v-else-if="isError" class="tt-state fail" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round"><path d="M8 8l8 8M16 8l-8 8" /></svg>
        <svg v-else class="tt-state ok" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M6 12.5l3.5 3.5L18 7.5" /></svg>
        <svg class="tt-chevron small" :class="{ flipped: open }" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M8 10l4 4 4-4" /></svg>
      </span>
    </button>

    <div v-if="open" class="tt-tool-detail">
      <!-- 效果层：这一步实际读了什么 / 改了什么（来自工具结果与服务端 diff，不是模型入参） -->
      <template v-if="effect">
        <div v-if="effect.kind === 'error'" class="tt-fail">{{ effect.message }}</div>

        <template v-else-if="effect.kind === 'task'">
          <div class="tt-detail-label">子任务结案报告</div>
          <SubagentReport :effect="effect" />
        </template>

        <template v-else-if="effect.kind === 'read'">
          <div class="tt-detail-label">读取范围</div>
          <div class="tt-reads">
            <div v-for="(r, k) in effect.reads" :key="k" class="tt-read-row">
              <span class="tt-read-path" :title="r.path">{{ r.path }}</span>
              <span class="tt-read-range">L{{ r.start }}-{{ r.end }} / 共 {{ r.total }} 行</span>
              <button
                class="tt-open-file"
                type="button"
                title="在右侧打开完整文件"
                @click.stop="$emit('open-file', { path: r.path, line: r.start || 1 })"
              >查看</button>
            </div>
          </div>
        </template>

        <template v-else-if="effect.kind === 'edit' || effect.kind === 'write'">
          <div class="tt-detail-head">
            <span class="tt-detail-label">{{ changeTitle }}</span>
            <span class="tt-detail-actions">
              <span v-if="diff" class="tt-diff-stat">
                <span class="add">+{{ diff.added || 0 }}</span>
                <span class="del">−{{ diff.removed || 0 }}</span>
              </span>
              <button
                v-if="targetPath"
                class="tt-open-file"
                type="button"
                title="在右侧打开完整文件"
                @click.stop="$emit('open-file', { path: targetPath, line: firstDiffLine })"
              >查看完整文件</button>
            </span>
          </div>
          <div v-if="diffState === 'loading'" class="tt-detail-label">正在读取变更…</div>
          <ToolDiff v-else-if="diffState === 'done' && diff" :diff="diff" :path="targetPath" />
          <div v-else-if="diffState === 'empty'" class="tt-detail-label">这一步没有产生内容差异</div>
          <div v-else-if="diffState === 'failed'" class="tt-detail-label">变更快照不可用，可在下方查看原始结果</div>
          <div v-else-if="!needsDiff" class="tt-detail-label">没有可定位的变更记录，可在下方查看原始结果</div>
        </template>

        <template v-else-if="effect.kind === 'delete'">
          <div class="tt-detail-label">{{ effect.summary }}</div>
        </template>

        <button class="tt-raw-toggle" type="button" :aria-expanded="showRaw" @click="showRaw = !showRaw">
          {{ showRaw ? '收起原始参数与结果' : '查看原始参数与结果' }}
        </button>
        <template v-if="showRaw">
          <template v-if="argsText">
            <div class="tt-detail-label">参数</div>
            <pre class="tt-pre">{{ argsText }}</pre>
          </template>
          <template v-if="resultText">
            <div class="tt-detail-label">结果</div>
            <pre class="tt-pre">{{ resultText }}</pre>
          </template>
          <div v-if="!argsText && !resultText" class="tt-detail-label">这一步没有可展示的参数或结果</div>
        </template>
      </template>

      <!-- 其它工具（搜索/抓取/保存的代码/执行命令等）保持参数 + 结果直接展示 -->
      <template v-else>
        <template v-if="argsText">
          <div class="tt-detail-label">参数</div>
          <pre class="tt-pre">{{ argsText }}</pre>
        </template>
        <template v-if="resultText">
          <div class="tt-detail-label">结果</div>
          <pre class="tt-pre">{{ resultText }}</pre>
        </template>
        <div v-if="!argsText && !resultText" class="tt-detail-label">这一步没有可展示的参数或结果</div>
      </template>

      <button v-if="seg.opId" class="tt-undo" type="button" @click.stop="$emit('undo-op', seg.opId)">
        撤销这次改动
      </button>
    </div>
  </div>
</template>

<script setup>
/**
 * 思考流里的单个工具步骤：行(动作 + 目标 + 效果摘要) + 展开后的效果层。
 * <p>
 * 改文件/读文件的展开内容以"效果"为主：读文件显示实际行区间与总行数，改文件按 opId 从服务端拉
 * 这一步相对上一版的 diff（结构化行，见 ToolDiff）。原始参数降级为二级折叠，只用于排查。
 * 其它工具没有效果层，继续直接展示参数与结果。
 */
import { computed, ref, watch } from 'vue'
import { describeTool, execBadge, prettyArgs, clipText } from '@/utils/toolTrace'
import { describeEffect, canLoadDiff } from '@/utils/toolEffect'
import { getFileVersions } from '@/api/fileVersions'
import { fmtDuration } from '@/utils/format'
import { fileTypeIconOf } from '@/utils/fileTypeIcon'
import FileTypeIcon from '@/components/FileTypeIcon.vue'
import ToolDiff from '@/components/ToolDiff.vue'
import SubagentReport from '@/components/SubagentReport.vue'

const props = defineProps({
  /** {name, args, result, status, id, opId, ms} */
  seg: { type: Object, required: true },
  /** 历史消息的会话 ID；流式结束前可能为空，opId 回填后随 watch 触发加载 */
  sessionId: { type: String, default: '' }
})
defineEmits(['undo-op', 'open-file'])

const open = ref(false)
const showRaw = ref(false)
const diff = ref(null)
/** idle | loading | done | empty | failed */
const diffState = ref('idle')
let requestedKey = ''
let reqToken = 0

const info = computed(() => describeTool(props.seg.name, props.seg.args))
const effect = computed(() => describeEffect(props.seg.name, props.seg.result))

/** 文件类工具在行首显示彩色文件类型图标（HTML 盾牌 / JS 黄块…），其它工具仍用动作线框图标 */
const FILE_TOOLS = new Set(['workspace_read', 'workspace_write', 'workspace_edit', 'workspace_delete', 'workspace_list', 'present_files'])
const fileIcon = computed(() => {
  if (!FILE_TOOLS.has(props.seg.name)) return null
  const p = pathOfArgs(props.seg.args) || firstListedPath(props.seg.args)
  return p ? fileTypeIconOf(p) : null
})

function firstListedPath(raw) {
  if (!raw) return ''
  try {
    const a = JSON.parse(String(raw))
    const list = a?.paths || a?.files || a?.remove
    if (!Array.isArray(list)) return ''
    return String(list.find((x) => x != null && String(x).trim()) || '')
  } catch (e) {
    return ''
  }
}
const status = computed(() => props.seg.status || 'done')
const isError = computed(() => status.value === 'error' || effect.value?.kind === 'error' || effect.value?.failed === true)
const exec = computed(() => (status.value === 'running' ? null : execBadge(props.seg.name, props.seg.result)))
const argsText = computed(() => prettyArgs(props.seg.args))
const resultText = computed(() => (props.seg.result ? clipText(props.seg.result) : ''))
const needsDiff = computed(() => canLoadDiff(props.seg.name, props.seg.opId))
/** 被读/被改文件路径：既用于 diff 的语法高亮，也是「查看完整文件」的目标 */
const targetPath = computed(() => pathOfArgs(props.seg.args))
/** 打开完整文件时定位到 diff 第一处改动（新增行优先用新文件行号；纯删除用旧行号） */
const firstDiffLine = computed(() => {
  const rows = diff.value?.lines || []
  const add = rows.find((l) => l.type === 'add' && l.newNo > 0)
  if (add) return add.newNo
  const del = rows.find((l) => l.type === 'del' && l.oldNo > 0)
  if (del) return Math.max(1, del.oldNo)
  const eq = rows.find((l) => l.type === 'equal' && l.newNo > 0)
  return eq ? eq.newNo : 1
})
const changeTitle = computed(() => effect.value?.kind === 'edit' ? '改动内容' : (effect.value?.mode === 'overwrite' ? '覆写内容' : '新文件内容'))
/** 行内定位符：diff 拿到后显示 +x −y，否则退回效果层摘要；绝不从入参 offset/limit 推 */
const locator = computed(() => {
  if (diff.value && needsDiff.value) return `+${diff.value.added || 0} −${diff.value.removed || 0}`
  return effect.value?.locator || ''
})

function pathOfArgs(raw) {
  if (!raw) return ''
  try {
    const p = JSON.parse(String(raw))
    return p && typeof p === 'object' ? String(p.path || p.file_path || '') : ''
  } catch (e) {
    return ''
  }
}

async function loadDiff() {
  if (!needsDiff.value || !props.sessionId) return
  const path = pathOfArgs(props.seg.args)
  if (!path) return
  const key = `${props.sessionId}|${props.seg.opId}|${path}`
  if (key === requestedKey) return
  requestedKey = key
  const token = ++reqToken
  diff.value = null
  diffState.value = 'loading'
  try {
    const res = await getFileVersions(props.sessionId, path, props.seg.opId)
    if (token !== reqToken) return
    const sd = res?.selectedDiff
    if (!sd) {
      diff.value = null
      diffState.value = 'failed'
    } else if (!Array.isArray(sd.lines) || !sd.lines.length) {
      diff.value = null
      diffState.value = 'empty'
    } else {
      diff.value = sd
      diffState.value = 'done'
    }
  } catch (e) {
    if (token !== reqToken) return
    requestedKey = ''
    diff.value = null
    diffState.value = 'failed'
  }
}

function toggle() {
  open.value = !open.value
  if (open.value) loadDiff()
}

// opId 流式阶段就随 tool_result 下发, 历史回写只作兜底; sessionId 在新建会话时可能晚于流式步骤到达
// 用户恰好已经展开时补拉一次，不然要收起再点开才看得到 diff
watch(() => [props.seg.opId, props.sessionId, props.seg.name, props.seg.args], () => {
  if (open.value) loadDiff()
})
</script>

<style scoped>
.tt-tool { border-radius: 8px; margin: 8px 0; background: var(--dcdr-surface-faint); }
.tt-tool.running { background: var(--dcdr-accent-wash); }
.tt-tool-row {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 9px;
  background: transparent;
  border: none;
  border-radius: 8px;
  cursor: pointer;
  text-align: left;
  font-size: var(--dcdr-fs-sm);
  color: var(--dcdr-text-2);
}
.tt-tool-row:hover { background: var(--dcdr-hover); }
.tt-tool-icon { display: inline-flex; align-items: center; justify-content: center; flex: none; width: 16px; color: var(--dcdr-text-2); }
.tt-tool-icon svg { width: 14px; height: 14px; }
/* 固定最小宽度：所有 label 都不超过 4 个字，右侧目标才会对齐成一列 */
.tt-tool-label { font-weight: var(--dcdr-fw-semibold); color: var(--dcdr-text-1); flex: none; min-width: 4em; }
.tt-tool-target {
  font-family: var(--dcdr-font-mono);
  font-size: var(--dcdr-fs-xs);
  color: var(--dcdr-text-2);
  background: var(--dcdr-bg-subtle);
  border-radius: 5px;
  padding: 1px 6px;
  max-width: 60%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.tt-tool-locator {
  flex: none;
  font-family: var(--dcdr-font-mono);
  font-size: var(--dcdr-fs-xs);
  font-variant-numeric: tabular-nums;
  color: var(--dcdr-text-3);
  white-space: nowrap;
}
.tt-exec {
  flex: none; padding: 0 5px; border-radius: 4px;
  font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-xs);
  color: var(--dcdr-text-2); background: var(--dcdr-bg-subtle);
}
.tt-exec.bad { color: var(--dcdr-danger); }
.tt-tool-right { margin-left: auto; display: inline-flex; align-items: center; gap: 6px; flex: none; }
.tt-tool-cost { font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); }
.tt-state { width: 12px; height: 12px; }
.tt-state.ok { color: var(--dcdr-success); }
.tt-state.fail { color: var(--dcdr-danger); }
.tt-chevron { width: 14px; height: 14px; color: var(--dcdr-text-3); transition: transform 0.2s var(--dcdr-ease); }
.tt-chevron.small { width: 12px; height: 12px; }
.tt-chevron.flipped { transform: rotate(180deg); }
.tt-spin {
  width: 12px; height: 12px; flex: none;
  border: 1.6px solid var(--dcdr-accent-line);
  border-top-color: var(--dcdr-accent);
  border-radius: 50%;
  animation: ttSpin 0.75s linear infinite;
}
.tt-spin.small { width: 11px; height: 11px; border-width: 1.4px; }
@keyframes ttSpin { to { transform: rotate(360deg); } }

/* 展开区：效果层 + 二级折叠的参数/结果 */
.tt-tool-detail { padding: 2px 10px 9px 30px; animation: ttDetailIn 0.18s var(--dcdr-ease); }
@keyframes ttDetailIn { from { opacity: 0; transform: translateY(-3px); } }
.tt-detail-label { font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); margin: 6px 0 3px; }
.tt-detail-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.tt-detail-head .tt-detail-label { margin-bottom: 3px; }
.tt-detail-actions { display: inline-flex; align-items: center; gap: 8px; flex: none; }
.tt-diff-stat {
  display: inline-flex; gap: 6px; font-family: var(--dcdr-font-mono);
  font-size: var(--dcdr-fs-2xs); font-variant-numeric: tabular-nums;
}
.tt-diff-stat .add { color: var(--dcdr-success); }
.tt-diff-stat .del { color: var(--dcdr-danger); }
.tt-fail {
  font-size: var(--dcdr-fs-xs);
  line-height: 1.6;
  color: var(--dcdr-danger);
  padding: 6px 8px;
  border: 1px solid color-mix(in srgb, var(--dcdr-danger) 35%, transparent);
  border-radius: 6px;
  background: color-mix(in srgb, var(--dcdr-danger) 8%, transparent);
  word-break: break-word;
}
.tt-reads { display: flex; flex-direction: column; gap: 4px; }
.tt-read-row {
  display: flex; align-items: baseline; justify-content: space-between; gap: 10px;
  padding: 4px 8px; border-radius: 6px; background: var(--dcdr-bg-subtle);
  font-size: var(--dcdr-fs-xs);
}
.tt-read-path {
  font-family: var(--dcdr-font-mono); color: var(--dcdr-text-2);
  overflow: hidden; text-overflow: ellipsis; white-space: nowrap; min-width: 0;
}
.tt-read-range {
  flex: none; font-family: var(--dcdr-font-mono); font-variant-numeric: tabular-nums;
  color: var(--dcdr-text-3); white-space: nowrap;
}
.tt-open-file {
  flex: none;
  padding: 1px 8px;
  border: 1px solid var(--dcdr-border);
  border-radius: 6px;
  background: transparent;
  color: var(--dcdr-text-2);
  font-size: var(--dcdr-fs-2xs);
  line-height: 1.6;
  white-space: nowrap;
  cursor: pointer;
  transition: color var(--dcdr-dur) var(--dcdr-ease),
    border-color var(--dcdr-dur) var(--dcdr-ease),
    background-color var(--dcdr-dur) var(--dcdr-ease);
}
.tt-open-file:hover {
  color: var(--dcdr-accent);
  border-color: var(--dcdr-accent-line);
  background: var(--dcdr-accent-wash);
}
.tt-raw-toggle {
  margin-top: 8px;
  padding: 2px 0;
  background: transparent;
  border: none;
  cursor: pointer;
  font-size: var(--dcdr-fs-xs);
  color: var(--dcdr-text-3);
}
.tt-raw-toggle:hover { color: var(--dcdr-accent); }
.tt-pre {
  margin: 0;
  padding: 7px 9px;
  background: var(--dcdr-bg-subtle);
  border: 1px solid var(--dcdr-border);
  border-radius: 6px;
  font-family: var(--dcdr-font-mono);
  font-size: var(--dcdr-fs-xs);
  line-height: 1.55;
  color: var(--dcdr-text-2);
  white-space: pre-wrap;
  word-break: break-word;
  max-height: 220px;
  overflow: auto;
}
.tt-undo {
  margin-top: 8px;
  font-size: var(--dcdr-fs-xs);
  color: var(--dcdr-text-2);
  background: var(--dcdr-surface);
  border: 1px solid var(--dcdr-border);
  border-radius: 6px;
  padding: 2px 10px;
  cursor: pointer;
}
.tt-undo:hover { color: var(--dcdr-accent); border-color: var(--dcdr-accent); background: var(--dcdr-accent-wash); }
@media (prefers-reduced-motion: reduce) {
  .tt-tool-detail { animation: none; }
}
</style>
