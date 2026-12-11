<template>
  <section class="rb" :class="{ 'is-live': live, 'is-open': open }">
    <!-- 整行可点: 收起态的块只剩这一行, 点击热区必须覆盖整行, 不能只靠右侧小三角 -->
    <button class="rb-head" type="button" :aria-expanded="open" @click="toggle">
      <!-- 收缩态标题显示该段第一行内容而不是又一句「深度思考」: 多轮时一列全是同名行无法扫读,
           第一句就是这一轮在想什么。展开(或流式中)才用「深度思考」作段名, 免得和正文首行重复 -->
      <span class="rb-title" :class="{ 'is-preview': isPreview }" :title="isPreview ? headTitle : undefined">{{ headTitle }}</span>
      <span v-if="live" class="rb-dots"><i></i><i></i><i></i></span>
      <!-- 轮次序号: 一轮里想了三次时, "1/3" 是唯一能一眼看出"这是第几次想"的信息。
           只有一段时不显示 —— 单轮对话里它只是噪音 -->
      <span v-if="total > 1" class="rb-ord">{{ index + 1 }}/{{ total }}</span>
      <svg class="rb-chevron" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"
           stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M8 10l4 4 4-4" /></svg>
    </button>

    <!-- 高度动画: grid 行高 0fr<->1fr 平滑展开/收起(外层 ThinkingTrace 的 tt-body 同一手法)。
         正文懒挂载(mounted): 从没展开过的历史块不跑 markdown 解析与高亮(保留原 v-if 的性能收益),
         第一次展开后保持挂载, 之后的收起/展开走动画且不重复解析 -->
    <div class="rb-collapse" :class="{ open }">
      <div class="rb-clip" :inert="!open">
        <div v-if="mounted" class="rb-body">
          <ThinkingReason :text="text" @preview-code="$emit('preview-code', $event)" />
        </div>
      </div>
    </div>
  </section>
</template>

<script setup>
/**
 * 一轮思考 = 一个独立的折叠块(对齐 CodeBuddy 的 ReasoningRenderer)。
 *
 * <p>为什么不再把所有轮次塞进同一个容器: 同一轮 agent 循环里模型会"想 → 调工具 → 又想 → 再调"，
 * 塞进一个容器时轮次边界只剩 12px 段间距与一根竖线，读起来是一整段流水；每轮独立成块之后，
 * 一轮结束就自动收成一行"深度思考"，多轮过程变成可扫读的大纲 —— 想了几次、中间做了什么，不必读内容。
 *
 * <p>展开策略：流式中展开；一旦本段不再是"最后一段"(后面来了工具或下一轮思考)就自动收起。
 * 用户手动点过之后一律尊重手动选择，不再自动改动。
 */
import { computed, ref, watch } from 'vue'
import ThinkingReason from '@/components/ThinkingReason.vue'

const props = defineProps({
  /** 本段思考原文 */
  text: { type: String, default: '' },
  /** 是否仍在逐 token 增长(只有"最后一段且模型还没开始写正文"才会是 true) */
  live: { type: Boolean, default: false },
  /** 第几段(从 0 开始) */
  index: { type: Number, default: 0 },
  /** 本轮共有几段思考 */
  total: { type: Number, default: 1 },
  /** 历史回看场景默认展开(如「任务对话」页) */
  defaultOpen: { type: Boolean, default: false }
})
defineEmits(['preview-code'])

const open = ref(props.live || props.defaultOpen)
/** 用户是否手动干预过: 干预之后所有自动展开/自动收起都让位 */
const manual = ref(false)
/** 正文是否已挂载过: 第一次展开时挂载(付出 markdown 解析代价), 之后保持挂载供折叠动画使用 */
const mounted = ref(props.live || props.defaultOpen)
watch(open, (v) => { if (v) mounted.value = true })

function toggle() {
  open.value = !open.value
  manual.value = true
}

/**
 * 收缩态预览标题: 该段第一行有实质内容的话就用它(去掉 markdown 标记), 否则回退「深度思考」。
 * 只取第一行: 它通常是这一轮的结论/计划句; 取首句要断句, 长句截断后反而不如首行可读。
 */
const preview = computed(() => {
  for (const line of (props.text || '').split('\n')) {
    const t = line.replace(/^\s*(#{1,6}\s+|>\s*|[-*+]\s+|\d+[.)]\s+)/, '').replace(/[*_`>#]/g, '').trim()
    if (t) return t
  }
  return ''
})
const isPreview = computed(() => !props.live && !open.value && !!preview.value)
const headTitle = computed(() => (isPreview.value ? preview.value : '深度思考'))

watch(() => props.live, (v) => {
  if (v) {
    open.value = true
    manual.value = false
  } else if (!manual.value) {
    open.value = props.defaultOpen
  }
})
</script>

<style scoped>
.rb { margin: 6px 0; }
.rb:first-child { margin-top: 0; }

.rb-head {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 2px 0;
  background: transparent;
  border: none;
  text-align: left;
  cursor: pointer;
  font-size: var(--dcdr-fs-xs);
  color: var(--dcdr-text-3);
}
.rb-title { color: var(--dcdr-text-2); font-weight: var(--dcdr-fw-medium); transition: color var(--dcdr-dur) var(--dcdr-ease); }
/* 预览标题占满行内剩余空间并省略: 长句不挤掉右侧的轮次与箭头 */
.rb-title.is-preview { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.rb-head:hover .rb-title { color: var(--dcdr-text-1); }
.rb.is-live .rb-title { color: var(--dcdr-accent); }
.rb-ord { font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); font-variant-numeric: tabular-nums; }

.rb-chevron {
  width: 12px;
  height: 12px;
  flex: none;
  color: var(--dcdr-text-3);
  transform: rotate(-90deg);
  transition: transform var(--dcdr-dur) var(--dcdr-ease);
}
.rb.is-open .rb-chevron { transform: rotate(0deg); }

/*
 * 正文: 左侧 2px 竖线是"这是模型的内心话"的唯一视觉标记 —— 与工具行(浅底圆角块)刻意两套语言,
 * 一眼能分出"想"和"做"。
 *
 * 这里不设 max-height: 外层容器已有 min(60vh, 520px) 上限, 再套一层内滚动会变成
 * "滚到底了页面没动"的双滚动条。历史上长思考由外层容器统一承载。
 */
/* 折叠高度动画: grid 行高过渡, clip 只负责裁切(见模板注释) */
.rb-collapse { display: grid; grid-template-rows: 0fr; transition: grid-template-rows 0.25s var(--dcdr-ease); }
.rb-collapse.open { grid-template-rows: 1fr; }
.rb-clip { min-height: 0; overflow: hidden; }
@media (prefers-reduced-motion: reduce) {
  .rb-collapse { transition: none; }
}

.rb-body {
  margin: 4px 0 8px;
  padding-left: 12px;
  border-left: 2px solid var(--dcdr-border);
  font-size: var(--dcdr-fs-sm);
  line-height: var(--dcdr-lh-relaxed);
  color: var(--dcdr-text-2);
  word-break: break-word;
}
.rb.is-live .rb-body { border-left-color: var(--dcdr-accent-line); }

/* 三点跳动: 与首页"正在思考"同一套视觉语言 */
.rb-dots { display: inline-flex; gap: 3px; align-items: center; }
.rb-dots i {
  width: 3px;
  height: 3px;
  border-radius: 50%;
  background: var(--dcdr-accent);
  animation: rbDot 1.1s ease-in-out infinite;
}
.rb-dots i:nth-child(2) { animation-delay: 0.15s; }
.rb-dots i:nth-child(3) { animation-delay: 0.3s; }
@keyframes rbDot {
  0%, 100% { opacity: 0.3; transform: translateY(0); }
  50% { opacity: 1; transform: translateY(-2px); }
}
</style>
