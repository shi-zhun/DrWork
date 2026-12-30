<template>
  <div class="tt" :class="{ 'is-live': live, 'is-open': open }">
    <button class="tt-head" type="button" :aria-expanded="open" @click="toggle">
      <span class="tt-mark" :class="live ? 'running' : 'finished'">
        <span v-if="live" class="tt-spin"></span>
        <svg v-else viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.9" stroke-linecap="round" stroke-linejoin="round"><path d="M5 12.5l4.2 4.2L19 7"/></svg>
      </span>
      <span class="tt-title">{{ live ? '处理中' : '已完成' }}</span>
      <span v-if="live && elapsed > 0" class="tt-meta">{{ elapsed }}s</span>
      <span v-else-if="!live && durationText" class="tt-meta">{{ durationText }}</span>
      <span v-if="reasonCount > 1" class="tt-meta">{{ reasonCount }} 轮</span>
      <span v-if="toolCount" class="tt-meta">{{ toolCount }} 个工具</span>
      <span v-if="summaryText && !live" class="tt-meta tt-summary" :title="summaryText">{{ summaryText }}</span>
      <span v-if="timelineNodes.length" class="tt-timeline" aria-hidden="true">
        <i
          v-for="(n, i) in timelineNodes"
          :key="i"
          class="tt-node"
          :class="['is-' + n.type, { 'is-running': n.running }]"
          :title="n.label"
        />
      </span>
      <span v-if="runningTasks.length" class="tt-meta">{{ runningTasks.length > 1 ? runningTasks.length + ' 个子任务并行中' : '子任务运行中' }}</span>
      <span v-else-if="subtaskCount" class="tt-meta">{{ subtaskCount }} 个子任务</span>
      <svg class="tt-chevron" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M8 10l4 4 4-4"/></svg>
    </button>

    <!-- 高度动画同 ReasoningBlock: grid 行高过渡, 不再 v-show 硬显隐;
         inert 让收起时里面的工具按钮不可聚焦(剪裁掉的高度不该还能被 Tab 到) -->
    <div class="tt-collapse" :class="{ open }">
      <div class="tt-clip" :inert="!open">
        <div ref="bodyEl" class="tt-body" @scroll.passive="onBodyScroll">
      <template v-for="(seg, i) in view" :key="i">
        <!-- 思考文本：每一轮思考独立成一个可折叠块（自带标题与收起态），与工具步骤同一条时间线。
             顺序就是模型"先想什么、再做什么"的真实顺序：轮次边界靠块的边界表达，不靠段间距 -->
        <ReasoningBlock v-if="seg.kind === 'reason'" :text="seg.text" :live="seg.live"
                        :index="seg.ord" :total="seg.total" :default-open="defaultOpen"
                        @preview-code="$emit('preview-code', $event)" />

        <!-- 状态提示：准备阶段的临时说明（识别图片/检索知识库…），做完即被下一步覆盖 -->
        <div v-else-if="seg.kind === 'note'" class="tt-note">{{ seg.text }}</div>

        <!-- 工具步骤：行 + 展开后的效果层（读取行区间 / 服务端 diff）由子组件承载 -->
        <ToolStepItem
          v-else
          :seg="seg"
          :session-id="sessionId"
          @undo-op="$emit('undo-op', $event)"
          @open-file="$emit('open-file', $event)"
        />
      </template>

      <!-- 思考中/工具执行中的实时提示，跟在最后一步后面，像"正在读第 3 个文件" -->
      <div v-if="live && liveText" class="tt-live">
        <span class="think-dots"><i></i><i></i><i></i></span>
        <span>{{ liveText }}</span>
      </div>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup>
/**
 * 思考流：把「模型的想法」和「工具的执行」放在同一个折叠容器里，按发生顺序排成一条时间线。
 *
 * <p>为什么不分成「思考面板 + 工具面板」两块：那样用户读到的顺序是"先看完所有想法，再看到所有工具"，
 * 而真实过程是想了 → 读了文件 → 又想了 → 又搜了一下。分成两块等于把时间线拆散，
 * 还在两处各占一份纵向空间；合起来之后，一次回答的过程是从头到尾顺着读下来的。
 *
 * <p>两级折叠：外层是本轮的总览（用时 / 几轮思考 / 几个工具），内层每一轮思考各自成一个可折叠块
 * （见 {@link ReasoningBlock}）。这样 agent 循环跑了几轮、每轮想了什么，收起态下也是一份可扫读的大纲 ——
 * 单层容器做不到这件事，所有轮次只能挤成一整段流水。
 *
 * <p>折叠策略：流式过程中外层展开并自动跟随最新一步，内层只有"正在写的那一轮"展开；
 * 一轮结束（后面来了工具或下一轮思考）它自己收成一行；用户手动点过之后一律尊重手动选择。
 */
import { computed, nextTick, ref, watch } from 'vue'
import ReasoningBlock from '@/components/ReasoningBlock.vue'
import ToolStepItem from '@/components/ToolStepItem.vue'
import { useElapsed } from '@/composables/useElapsed'
import { fmtDuration } from '@/utils/format'
import { describeTool } from '@/utils/toolTrace'

const props = defineProps({
  /** 时间线段落：{kind:'reason', text} | {kind:'tool', name, args, result, status, ms, opId} | {kind:'note', text} */
  segments: { type: Array, default: () => [] },
  /** 会话 ID：工具步骤按 opId 拉这一版的 diff 时需要 */
  sessionId: { type: String, default: '' },
  /** 是否仍在流式生成（决定展开/计时/动画） */
  live: { type: Boolean, default: false },
  /** 初始是否展开（「任务对话」这类回看页面传 true：用户点进来就想看过程） */
  defaultOpen: { type: Boolean, default: false },
  /** 流式起始时刻（时间戳；流式秒数由本组件自持计时，见 useElapsed——父组件逐秒传值会让整页跟着重渲染） */
  startedAt: { type: Number, default: null },
  /** 正文是否已经开始输出（一开始输出就自动收起，把视线让给答案） */
  hasAnswer: { type: Boolean, default: false },
  /** 流式态的临时状态提示（"正在识别图片…"），跟在时间线末尾 */
  liveNote: { type: String, default: '' },
  /** 本轮总耗时（ms，取自消息 durationMs）；历史消息展示"已完成 + 耗时" */
  durationMs: { type: Number, default: null }
})
// 只声明事件：模板里用 $emit 抛，脚本内不再持有 emit
defineEmits(['undo-op', 'preview-code', 'open-file'])

/** 流式已进行秒数（live 时显示在标题旁；startedAt 为空的历史消息恒 0、不显示） */
const elapsed = useElapsed(computed(() => props.startedAt))
const durationText = computed(() => {
  const ms = props.durationMs
  if (ms === null || ms === undefined || !Number.isFinite(Number(ms)) || Number(ms) < 0) return ''
  return fmtDuration(ms)
})

const open = ref(props.defaultOpen || props.live)
/** 用户是否手动干预过展开状态：干预之后所有"自动收起/自动展开"都让位 */
const manual = ref(false)
function toggle() {
  open.value = !open.value
  manual.value = true
}

const toolCount = computed(() => props.segments.filter(s => s.kind === 'tool').length)
/** 本轮想过几轮：外层总览与内层序号共用同一个值 */
const reasonCount = computed(() => props.segments.filter(s => s.kind === 'reason').length)

/** 正在跑的子任务：并行时单条 statusHint 会被后一条覆盖，以标识自身的 running 状态为准 */
const runningTasks = computed(() =>
  props.segments.filter(s => s.kind === 'subtask' && s.status === 'running'))
/** 时间线里出现过的子任务数（头部总览「N 个子任务」） */
const subtaskCount = computed(() => props.segments.filter(s => s.kind === 'subtask').length)

/** 运行时间线：把思考 / 工具 / 子任务按发生顺序压成一排小圆点，收起态也能看出这一轮的节奏 */
const timelineNodes = computed(() => {
  const list = []
  for (const seg of props.segments) {
    if (seg.kind === 'reason') {
      list.push({ type: 'reason', label: '思考', running: !!seg.live })
    } else if (seg.kind === 'tool') {
      const d = describeTool(seg.name, seg.args)
      list.push({
        type: 'tool',
        label: d.label + (d.target ? ' ' + d.target : ''),
        running: seg.status === 'running' || seg.status === 'pending'
      })
    } else if (seg.kind === 'subtask') {
      list.push({ type: 'subtask', label: seg.description || '子任务', running: seg.status === 'running' })
    }
  }
  return list.slice(-24)
})

/** 结束后的一行摘要：按动作归类计数，如「读取 3 · 修改 2 · 执行 1」 */
const summaryText = computed(() => {
  const counts = new Map()
  for (const seg of props.segments) {
    if (seg.kind !== 'tool') continue
    const key = describeTool(seg.name, seg.args).label.replace(/^已/, '')
    counts.set(key, (counts.get(key) || 0) + 1)
  }
  return [...counts.entries()].map(([k, v]) => `${k} ${v}`).join(' · ')
})

const liveText = computed(() => {
  const tasks = runningTasks.value
  if (!tasks.length) return props.liveNote
  const names = tasks.map(t => t.description).filter(Boolean)
  const head = tasks.length > 1 ? `正在并行执行 ${tasks.length} 个子任务` : '正在执行子任务'
  return names.length ? `${head}：${names.join('、')}` : head
})

/**
 * 这一段是不是"仍在生成的那一轮思考"。
 * <p>三个条件缺一不可：整体仍在流式；正文还没开始输出（一开始输出就说明思考已经结束，
 * 只是 segments 里没有正文这个段落，靠位置判断不出来）；而且是最后一段。
 */
function isLiveReason(i, len) {
  return props.live && !props.hasAnswer && i === len - 1
}

/** 模板视图：思考段落补上序号/当前轮标记，工具段落原样交给 ToolStepItem 自行翻译。
 *  subtask 片段不在这里铺开（顶部「子任务」分派块已展示明细），只用于头部计数/并行提示。 */
const view = computed(() => {
  const visible = props.segments.filter(s => s.kind !== 'subtask')
  const total = reasonCount.value
  let ord = -1
  return visible.map((seg, i) => {
    if (seg.kind === 'reason') {
      ord += 1
      return { kind: 'reason', text: seg.text, ord, total, live: isLiveReason(i, visible.length) }
    }
    return seg
  })
})

// 流式结束(通常是消息已落库、该组件被换掉)后收起，保持与历史消息一致的默认态
watch(() => props.live, (v) => {
  if (v) {
    open.value = true
    manual.value = false
    nearBottom.value = true
  } else if (!manual.value) {
    open.value = props.defaultOpen
  }
})

// 正文开始输出时不再整块收起：每一轮思考会各自收成一行(见 ReasoningBlock 的 live 切换)，
// 留下的是一份几行的过程大纲。整块收起会把这份大纲一起抹掉，等于又回到"过程看不见"。
// 只有外层被用户手动收起过，才保持收起。

const bodyEl = ref(null)
/** 距底部多少像素以内算"贴底"：与消息区同一阈值，轻微滚动不算离开 */
const BOTTOM_THRESHOLD = 120
/** 是否贴着思考面板底部：用户上滚回看时不再把视口拽回最新内容 */
const nearBottom = ref(true)
function onBodyScroll() {
  const el = bodyEl.value
  if (el) nearBottom.value = el.scrollHeight - el.scrollTop - el.clientHeight <= BOTTOM_THRESHOLD
}

/** 内容尾部签名：思考文本按 token 增长、工具步骤按条增加，两者都要触发自动跟随 */
const tail = computed(() => {
  const n = props.segments.length
  if (!n) return 0
  const last = props.segments[n - 1]
  return n * 100000 + (last.text ? last.text.length : 0) + (last.status === 'done' ? 1 : 0)
})
watch(tail, () => {
  if (!props.live || !open.value || !nearBottom.value) return
  nextTick(() => {
    const el = bodyEl.value
    if (el) el.scrollTop = el.scrollHeight
  })
})
</script>

<style scoped>
.tt {
  margin-bottom: 8px;
}
/* 流式态只亮标题, 不整圈亮 accent —— 标题与转圈已经是"正在思考"的信号 */

/* 头部是一整条可点区域：折叠容器的点击热区不该只有一个 12px 的小三角 */
.tt-head {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 4px 0;
  background: transparent;
  border: none;
  cursor: pointer;
  text-align: left;
  font-size: var(--dcdr-fs-sm);
  color: var(--dcdr-text-2);
}
.tt-head:hover .tt-title { color: var(--dcdr-text-1); }
.tt-head:hover .tt-chevron { color: var(--dcdr-text-1); }
.tt-mark { display: inline-flex; align-items: center; justify-content: center; width: 15px; height: 15px; flex: none; color: var(--dcdr-text-3); }
/* 完成态标记用中性灰: 「思考完」不是成功/失败事件, 绿色对勾会和每个工具行的成功勾叠在一起抢眼 */
.tt-mark.finished { color: var(--dcdr-text-3); }
.tt-mark svg { width: 13px; height: 13px; }
.tt-title { font-weight: var(--dcdr-fw-semibold); color: var(--dcdr-text-1); }
.is-live .tt-title { color: var(--dcdr-accent); }
/* 秒数每秒跳一次, 等宽数字避免宽度抖动把后面的"个工具"推来推去 */
.tt-meta { font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); font-variant-numeric: tabular-nums; }
.tt-meta + .tt-meta::before { content: '·'; margin-right: 6px; }
.tt-summary {
  max-width: 46%;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}
.tt-timeline { display: inline-flex; align-items: center; gap: 3px; flex: none; }
.tt-node { width: 7px; height: 7px; border-radius: 50%; background: var(--dcdr-text-3); display: inline-block; }
/* 形状区分类型: 空心环=思考 / 实心点=工具 / 菱形=子任务 */
.tt-node.is-reason { background: transparent; border: 1.5px solid var(--dcdr-accent); opacity: 0.85; }
.tt-node.is-tool { background: var(--dcdr-success); }
.tt-node.is-subtask { width: 6px; height: 6px; border-radius: 1px; background: var(--dcdr-warning); transform: rotate(45deg); }
.tt-node.is-running { animation: tt-node-pulse 1.1s ease-in-out infinite; }
@keyframes tt-node-pulse { 50% { opacity: 0.25; } }
@media (prefers-reduced-motion: reduce) {
  .tt-node.is-running { animation: none; }
}
.tt-chevron { width: 14px; height: 14px; margin-left: auto; color: var(--dcdr-text-3); transition: transform 0.2s var(--dcdr-ease); }
.tt.is-open .tt-chevron { transform: rotate(180deg); }
.tt-chevron.small { margin-left: 0; width: 12px; height: 12px; }
.tt-chevron.flipped { transform: rotate(180deg); }

/* 折叠高度动画: grid 行高过渡(与 ReasoningBlock 同一手法), clip 只负责裁切 */
.tt-collapse { display: grid; grid-template-rows: 0fr; transition: grid-template-rows 0.28s var(--dcdr-ease); }
.tt-collapse.open { grid-template-rows: 1fr; }
.tt-clip { min-height: 0; overflow: hidden; }
@media (prefers-reduced-motion: reduce) {
  .tt-collapse { transition: none; }
}

/* 时间线主体：限高 + 内部滚动，避免"一段长思考把答案顶到两屏之外"。
   上限跟视口走: 固定 420px 在小窗口里只剩一条缝, 大屏上又读不到两段 */
.tt-body {
  max-height: min(60vh, 520px);
  overflow-y: auto;
  padding: 2px 0 8px;
}

/* 单轮思考的排版与折叠在 ReasoningBlock 里(标题行 + 左侧竖线 + 段内 markdown 交给 ThinkingReason);
   这里只管时间线的容器与工具行, 不重复定义思考样式 —— 两边各一份, 改一处必漏一处。
   状态提示没有竖线, 左缩进与思考正文对齐，读起来是同一列内容 */
.tt-note { font-size: var(--dcdr-fs-sm); color: var(--dcdr-text-3); padding: 4px 0 4px 12px; margin: 6px 0; }

/* 实时提示 */
.tt-live { display: flex; align-items: center; gap: 7px; padding: 6px 0 2px 2px; font-size: var(--dcdr-fs-sm); color: var(--dcdr-text-2); }

/* 旋转圈：思考中与"正在执行"共用 */
.tt-spin {
  width: 12px; height: 12px; flex: none;
  border: 1.6px solid var(--dcdr-accent-line);
  border-top-color: var(--dcdr-accent);
  border-radius: 50%;
  animation: ttSpin 0.75s linear infinite;
}
.tt-spin.small { width: 11px; height: 11px; border-width: 1.4px; }
@keyframes ttSpin { to { transform: rotate(360deg); } }

/* 三点跳动：沿用首页已有的 think-dots 视觉语言 */
.think-dots { display: inline-flex; gap: 3px; align-items: center; }
.think-dots i { width: 4px; height: 4px; border-radius: 50%; background: var(--dcdr-accent); animation: ttDot 1.1s ease-in-out infinite; }
.think-dots i:nth-child(2) { animation-delay: 0.15s; }
.think-dots i:nth-child(3) { animation-delay: 0.3s; }
@keyframes ttDot { 0%, 100% { opacity: 0.3; transform: translateY(0); } 50% { opacity: 1; transform: translateY(-2px); } }
</style>
