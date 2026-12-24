<template>
  <!-- 每条回答的 Token 消耗入口 + 明细弹层（V4.1）。
       弹层用 el-popover（teleport 到 body，自动避让视口/外点关闭）；popper 容器样式写在下方非 scoped 块。 -->
  <el-popover trigger="click" placement="top-start" :width="304" :show-arrow="false"
              popper-class="token-detail-popper" :teleported="true">
    <template #reference>
      <button type="button" class="token-trigger" :title="`查看 Token 消耗明细（${fmtNumber(total)} tokens）`"
              aria-label="查看 Token 消耗明细" @click.stop>
        <svg class="token-ic" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"
             stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <path d="M13 3.5L5.5 13h5.2L10 20.5 18.5 11h-5.4L13 3.5z" />
        </svg>
        <span>本次消耗 <b>{{ formatTokens(total) }}</b> tokens</span>
        <svg class="token-chev" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"
             stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <path d="M6 9l6 6 6-6" />
        </svg>
      </button>
    </template>

    <div class="td-panel" role="dialog" aria-label="Token 消耗明细">
      <div class="td-head">
        <span class="td-title">Token 消耗明细</span>
      </div>

      <template v-if="detail">
        <div class="td-total">
          <span>总计</span>
          <b>{{ fmtNumber(detail.total) }}</b>
        </div>

        <section class="td-section">
          <div class="td-row td-parent">
            <span class="td-dot td-dot-input"></span>
            <span class="td-name">输入</span>
            <span class="td-val">{{ fmtNumber(detail.input) }}</span>
          </div>
          <div class="td-row td-child">
            <span class="td-dot td-dot-hit"></span>
            <span class="td-name">缓存命中</span>
            <span class="td-val">{{ fmtNumber(detail.cacheRead) }}</span>
          </div>
          <div class="td-row td-child">
            <span class="td-dot td-dot-miss"></span>
            <span class="td-name">缓存未命中</span>
            <span class="td-val">{{ fmtNumber(detail.cacheMiss) }}</span>
          </div>
          <div class="td-row td-child">
            <span class="td-dot td-dot-write"></span>
            <span class="td-name">缓存写入</span>
            <span class="td-val">{{ fmtNumber(detail.cacheWrite) }}</span>
          </div>
        </section>

        <section class="td-section">
          <div class="td-row td-parent">
            <span class="td-dot td-dot-output"></span>
            <span class="td-name">输出</span>
            <span class="td-val">{{ fmtNumber(detail.output) }}</span>
          </div>
          <div class="td-row td-child td-plain">
            <span class="td-name">思考过程</span>
            <span class="td-val">{{ fmtNumber(detail.reasoning) }}</span>
          </div>
          <div class="td-row td-child td-plain">
            <span class="td-name">回复内容</span>
            <span class="td-val">{{ fmtNumber(detail.answer) }}</span>
          </div>
        </section>

        <div class="td-divider"></div>

        <div class="td-rate">
          <div class="td-rate-head">
            <span class="td-rate-label">
              <svg viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path d="M13 2L4.5 13.5H11L9.5 22 19 10h-6.5L13 2z" /></svg>
              缓存命中率
            </span>
            <b class="td-rate-val">{{ hitRateText }}</b>
          </div>
          <div v-if="detail.input > 0" class="td-bar" aria-hidden="true">
            <span v-for="seg in barSegments" :key="seg.key" class="td-seg"
                  :style="{ width: seg.width, background: seg.color }"></span>
          </div>
          <div class="td-legend">
            <span class="td-legend-item"><i class="td-legend-dot td-dot-hit"></i>命中</span>
            <span class="td-legend-item"><i class="td-legend-dot td-dot-write"></i>写入</span>
            <span class="td-legend-item"><i class="td-legend-dot td-dot-miss"></i>未命中</span>
          </div>
        </div>

        <div class="td-divider"></div>

        <button type="button" class="td-calls-toggle" :aria-expanded="callsOpen" @click="callsOpen = !callsOpen">
          <span>模型调用明细</span>
          <span class="td-calls-meta">
            {{ detail.calls?.length || 0 }} 次
            <svg class="td-calls-chev" :class="{ open: callsOpen }" viewBox="0 0 24 24" fill="none"
                 stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <path d="M9 6l6 6-6 6" />
            </svg>
          </span>
        </button>
        <ul v-if="callsOpen && detail.calls?.length" class="td-calls">
          <li v-for="(call, i) in detail.calls" :key="i" class="td-call">
            <div class="td-call-head">
              <span class="td-call-seq">#{{ i + 1 }}</span>
              <span class="td-call-purpose">{{ purposeLabel(call.purpose) }}</span>
              <span v-if="call.estimated" class="td-tag">估算</span>
              <span v-if="call.interrupted" class="td-tag td-tag-warn">中断</span>
              <span class="td-call-ms">{{ fmtDuration(call.durationMs) }}</span>
            </div>
            <div class="td-call-model">{{ call.model || '—' }}</div>
            <div class="td-call-nums">
              <span>输入 {{ fmtNumber(call.input) }}</span>
              <span v-if="call.cacheRead > 0">命中 {{ fmtNumber(call.cacheRead) }}</span>
              <span>输出 {{ fmtNumber(call.output) }}</span>
            </div>
          </li>
        </ul>
      </template>

      <template v-else>
        <div class="td-total">
          <span>总计</span>
          <b>{{ fmtNumber(total) }}</b>
        </div>
        <p class="td-empty">该消息生成于明细功能上线前，暂无输入 / 输出与缓存拆分明细。</p>
      </template>
    </div>
  </el-popover>
</template>

<script setup>
import { computed, ref } from 'vue'
import { fmtDuration, fmtNumber } from '@/utils/format'

const props = defineProps({
  /** 「本次消耗」数值（detail 为空时作为总计兜底） */
  tokenUsage: { type: Number, default: 0 },
  /** 后端下发的 TokenDetail（老消息为 null） */
  detail: { type: Object, default: null }
})

const callsOpen = ref(false)

const total = computed(() => {
  const n = Number(props.detail?.total ?? props.tokenUsage)
  return Number.isFinite(n) ? n : 0
})

/** 命中率：与成本口径一致的分母 = 输入总量；输入为 0 时不显示百分比避免除零 */
const hitRate = computed(() => {
  const d = props.detail
  if (!d || !d.input) return 0
  return Math.max(0, Math.min(100, (Number(d.cacheRead || 0) / d.input) * 100))
})
const hitRateText = computed(() => (props.detail?.input > 0 ? `${hitRate.value.toFixed(1)}%` : '—'))

/** 三段进度条：命中 / 写入 / 未命中，宽度按输入总量占比，三者之和恒为 100% */
const barSegments = computed(() => {
  const d = props.detail
  if (!d || !d.input) return []
  const pct = (v) => `${(Math.max(0, Number(v) || 0) / d.input) * 100}%`
  return [
    { key: 'hit', width: pct(d.cacheRead), color: 'var(--dcdr-success)' },
    { key: 'write', width: pct(d.cacheWrite), color: 'var(--dcdr-warning)' },
    { key: 'miss', width: pct(d.cacheMiss), color: 'var(--dcdr-danger)' }
  ]
})

/** 与消息下方标签同一口径：>=1000 用 K（一位小数） */
function formatTokens(value) {
  const n = Number(value) || 0
  return n >= 1000 ? `${(n / 1000).toFixed(1)}K` : String(n)
}

/** 把调用链 purpose 翻成人话：round-1 / round-2-wrapup / round-1-interject 等 */
function purposeLabel(purpose) {
  const p = String(purpose || '')
  if (!p) return '模型调用'
  if (p === 'round-last') return '收尾生成'
  const wrap = /^round-(\d+)-wrapup$/.exec(p)
  if (wrap) return `第 ${wrap[1]} 轮 · 收尾`
  const inter = /^round-(\d+)-interject$/.exec(p)
  if (inter) return `第 ${inter[1]} 轮 · 插话续写`
  const round = /^round-(\d+)$/.exec(p)
  if (round) return `第 ${round[1]} 轮生成`
  return p
}
</script>

<style scoped>
.token-trigger {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  margin-top: 8px;
  padding: 2px 8px;
  border-radius: 8px;
  background: var(--dcdr-bg-subtle);
  border: 1px solid var(--dcdr-border);
  font-family: inherit;
  font-size: var(--dcdr-fs-2xs);
  line-height: 1.5;
  color: var(--dcdr-text-3);
  font-variant-numeric: tabular-nums;
  cursor: pointer;
  transition: border-color var(--dcdr-dur) var(--dcdr-ease), color var(--dcdr-dur) var(--dcdr-ease),
    background-color var(--dcdr-dur) var(--dcdr-ease);
}
.token-trigger:hover,
.token-trigger:focus-visible {
  border-color: var(--dcdr-accent-line);
  background: var(--dcdr-surface);
  color: var(--dcdr-text-2);
}
.token-trigger b {
  font-weight: var(--dcdr-fw-semibold);
  color: var(--dcdr-text-2);
}
.token-ic { width: 11px; height: 11px; flex: none; color: var(--dcdr-text-2); }
.token-chev { width: 11px; height: 11px; flex: none; color: var(--dcdr-text-3); }

.td-panel {
  max-height: min(70vh, 520px);
  overflow-y: auto;
  padding: 14px 16px 12px;
  color: var(--dcdr-text-1);
  font-family: var(--dcdr-font-sans);
  font-size: var(--dcdr-fs-sm);
  line-height: var(--dcdr-lh-snug);
  text-align: left;
}
.td-head { display: flex; align-items: center; margin-bottom: 12px; }
.td-title { font-size: var(--dcdr-fs-md); font-weight: var(--dcdr-fw-semibold); color: var(--dcdr-text-1); }

.td-total {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 10px;
}
.td-total span { font-size: var(--dcdr-fs-md); font-weight: var(--dcdr-fw-semibold); color: var(--dcdr-text-1); }
.td-total b { font-size: var(--dcdr-fs-xl); font-weight: var(--dcdr-fw-bold); color: var(--dcdr-text-1); font-variant-numeric: tabular-nums; }

.td-section { margin-bottom: 10px; }
.td-row { display: flex; align-items: center; gap: 8px; min-height: 26px; }
.td-row.td-child { padding-left: 14px; }
.td-plain { padding-left: 22px; }
.td-parent .td-name { font-weight: var(--dcdr-fw-medium); color: var(--dcdr-text-1); }
.td-parent .td-val { font-weight: var(--dcdr-fw-medium); color: var(--dcdr-text-1); }
.td-child .td-name { color: var(--dcdr-text-2); }
.td-child .td-val { color: var(--dcdr-text-2); }
.td-name { flex: 1; min-width: 0; }
.td-val { flex: none; font-variant-numeric: tabular-nums; }

.td-dot { width: 8px; height: 8px; flex: none; border-radius: 2px; }
.td-dot-input { background: var(--dcdr-accent); }
.td-dot-output { background: var(--dcdr-accent-2); }
.td-dot-hit { background: var(--dcdr-success); }
.td-dot-write { background: var(--dcdr-warning); }
.td-dot-miss { background: var(--dcdr-danger); }

.td-divider { height: 1px; margin: 12px 0; background: var(--dcdr-border); }

.td-rate-head { display: flex; align-items: center; justify-content: space-between; gap: 8px; }
.td-rate-label { display: inline-flex; align-items: center; gap: 5px; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-2); }
.td-rate-label svg { width: 13px; height: 13px; flex: none; color: var(--dcdr-warning); }
.td-rate-val { font-size: var(--dcdr-fs-sm); font-weight: var(--dcdr-fw-semibold); color: var(--dcdr-success); font-variant-numeric: tabular-nums; }
.td-bar {
  display: flex;
  gap: 1px;
  height: 5px;
  margin-top: 8px;
  border-radius: var(--dcdr-radius-pill);
  overflow: hidden;
  background: var(--dcdr-hover);
}
.td-seg { height: 100%; transition: width var(--dcdr-dur) var(--dcdr-ease); }
.td-legend { display: flex; align-items: center; gap: 14px; margin-top: 8px; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
.td-legend-item { display: inline-flex; align-items: center; gap: 4px; }
.td-legend-dot { display: inline-block; width: 6px; height: 6px; border-radius: 2px; }

.td-calls-toggle {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
  padding: 2px 0;
  border: none;
  background: transparent;
  font-family: inherit;
  font-size: var(--dcdr-fs-xs);
  color: var(--dcdr-text-2);
  cursor: pointer;
}
.td-calls-toggle:hover { color: var(--dcdr-text-1); }
.td-calls-meta { display: inline-flex; align-items: center; gap: 3px; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); font-variant-numeric: tabular-nums; }
.td-calls-chev { width: 12px; height: 12px; flex: none; transition: transform var(--dcdr-dur) var(--dcdr-ease); }
.td-calls-chev.open { transform: rotate(90deg); }
.td-calls { list-style: none; margin: 8px 0 0; padding: 0; display: flex; flex-direction: column; gap: 8px; }
.td-call { padding: 8px 10px; border-radius: var(--dcdr-radius-inner); background: var(--dcdr-bg-subtle); border: 1px solid var(--dcdr-border); }
.td-call-head { display: flex; align-items: center; gap: 6px; }
.td-call-seq { font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
.td-call-purpose { flex: 1; min-width: 0; font-size: var(--dcdr-fs-2xs); font-weight: var(--dcdr-fw-medium); color: var(--dcdr-text-1); }
.td-call-ms { flex: none; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); font-variant-numeric: tabular-nums; }
.td-tag { flex: none; padding: 0 4px; border-radius: 4px; font-size: var(--dcdr-fs-2xs); line-height: 1.5; color: var(--dcdr-text-2); background: var(--dcdr-hover); }
.td-tag-warn { color: var(--dcdr-danger); background: var(--dcdr-hover); }
.td-call-model { margin-top: 2px; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.td-call-nums { display: flex; flex-wrap: wrap; gap: 4px 10px; margin-top: 4px; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-2); font-variant-numeric: tabular-nums; }
.td-empty { margin: 4px 0 0; font-size: var(--dcdr-fs-2xs); line-height: 1.6; color: var(--dcdr-text-3); }
</style>

<!-- 弹层容器被 teleport 到 body，scoped 够不到，按 popper-class 写全局样式（同 ModelDetailPopover） -->
<style>
.el-popover.token-detail-popper.el-popper {
  padding: 0;
  border: 1px solid var(--dcdr-border-strong);
  border-radius: 14px;
  background: var(--dcdr-surface);
  box-shadow: var(--dcdr-shadow-pop);
}
</style>
