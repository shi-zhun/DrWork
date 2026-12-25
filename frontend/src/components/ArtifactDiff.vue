<template>
  <div class="ad-wrap">
    <PierreDiff
      v-if="canRender"
      class="ad-pd"
      :lines="lines"
      :path="path"
      :mode="mode"
    />
    <!-- 旧版后端只返回拼好的文本行，没有真实行号、无法还原成标准 patch：
         退成简单只读列表，配合变更面板顶部的升级提示说明原因 -->
    <div v-else class="ad-legacy" role="list" aria-label="旧格式文本差异">
      <div v-for="(l, i) in legacyRows" :key="i" class="ad-legacy-row" :class="'r-' + l.type">
        <span class="ad-legacy-text">{{ l.text }}</span>
      </div>
    </div>
  </div>
</template>

<script setup>
/**
 * 文件级 diff 视图（产物面板 / 版本历史 / 会话变更面板共用）。
 * 新版走 @pierre/diffs（PierreDiff，按需加载 Shiki）；旧版文本 diff 走只读降级列表。
 * 两套渲染共用 --dcdr-codeview-* / --dcdr-diff-* 令牌，随 data-theme 切换深浅两套配色。
 */
import { computed } from 'vue'
import PierreDiff from '@/components/PierreDiff.vue'
import { buildUnifiedPatch } from '@/utils/diffPatch'

const props = defineProps({
  /** 后端 TextDiff.DiffLine：{ type, oldNo, newNo, text, skipped } */
  lines: { type: Array, default: () => [] },
  /** 文件路径：用于 diff 的语言高亮与 /dev/null 两侧文件名 */
  path: { type: String, default: '' },
  /** inline | side */
  mode: { type: String, default: 'inline' }
})

const canRender = computed(() => !!buildUnifiedPatch(props.lines, props.path))

const legacyRows = computed(() =>
  (props.lines || []).map((l) => {
    if (!l || typeof l !== 'object') return { type: 'equal', text: String(l ?? '') }
    const type = l.type || 'equal'
    if (type === 'hunk') return { type, text: l.text || '' }
    const sign = type === 'add' ? '+' : type === 'del' ? '−' : ' '
    return { type, text: `${sign}${l.text ?? ''}` }
  })
)
</script>

<style scoped>
.ad-wrap {
  display: flex;
  flex-direction: column;
  min-height: 100%;
  background: var(--dcdr-codeview-bg);
  color: var(--dcdr-codeview-fg);
}

.ad-pd { flex: 1 0 auto; }

.ad-legacy {
  display: flex;
  flex-direction: column;
  padding: 6px 0;
  overflow-x: auto;
  font-family: var(--dcdr-font-mono);
  font-size: var(--dcdr-fs-xs);
  line-height: 1.65;
  color: var(--dcdr-codeview-fg);
}

.ad-legacy-row {
  display: flex;
  padding: 0 12px;
  white-space: pre;
}

.ad-legacy-row.r-add {
  color: var(--dcdr-diff-add-fg);
  background: var(--dcdr-diff-add-bg);
}

.ad-legacy-row.r-del {
  color: var(--dcdr-diff-del-fg);
  background: var(--dcdr-diff-del-bg);
}

.ad-legacy-row.r-hunk {
  justify-content: center;
  padding: 2px 12px;
  color: var(--dcdr-codeview-dim);
  background: var(--dcdr-codeview-bar);
}
</style>
