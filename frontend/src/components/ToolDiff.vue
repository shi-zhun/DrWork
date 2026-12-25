<template>
  <div class="td-wrap">
    <div class="td">
      <PierreDiff :lines="diff.lines || []" :path="path" mode="inline" overflow="scroll" compact />
    </div>
    <div v-if="diff.truncated" class="td-note">变更过长，仅显示前一部分</div>
    <div v-if="diff.coarse" class="td-note">改动范围过大，按整段替换展示</div>
  </div>
</template>

<script setup>
/**
 * 单步改动的 diff 视图（数据来自后端 TextDiff.Result 的结构化行）。
 * <p>
 * 渲染交给 @pierre/diffs（PierreDiff 按需加载），与工作区变更面板、产物 diff 共用一套观感；
 * 旧行号列/折叠条由库根据 unified patch 生成，这里只保留截断与粗粒度提示。
 */
import PierreDiff from '@/components/PierreDiff.vue'

defineProps({
  /** {lines:[{type, oldNo, newNo, text, skipped}], added, removed, truncated, coarse} */
  diff: { type: Object, required: true },
  /** 被改文件路径：用于语言高亮 */
  path: { type: String, default: '' }
})
</script>

<style scoped>
.td-wrap {
  font-family: var(--dcdr-font-mono);
  font-size: var(--dcdr-fs-2xs);
  line-height: 1.6;
  color: var(--dcdr-codeview-fg);
}

.td {
  max-height: 240px;
  overflow: auto;
  background: var(--dcdr-codeview-bg);
  border: 1px solid var(--dcdr-codeview-border);
  border-radius: 6px;
}

.td-note {
  padding: 4px 8px;
  font-size: var(--dcdr-fs-2xs);
  color: var(--dcdr-warning);
  border-top: 1px solid var(--dcdr-codeview-border);
}
</style>
