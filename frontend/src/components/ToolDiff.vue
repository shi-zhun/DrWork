<template>
  <div class="td">
    <template v-for="(l, i) in diff.lines" :key="i">
      <div v-if="l.type === 'skip'" class="td-skip">… 省略 {{ l.skipped }} 行 …</div>
      <div v-else class="td-row" :class="'r-' + l.type">
        <span class="td-no">{{ l.oldNo || '' }}</span>
        <span class="td-no">{{ l.newNo || '' }}</span>
        <span class="td-sign">{{ l.type === 'add' ? '+' : l.type === 'del' ? '−' : ' ' }}</span>
        <span class="td-text">{{ l.text }}</span>
      </div>
    </template>
    <div v-if="diff.truncated" class="td-note">变更过长，仅显示前一部分</div>
    <div v-if="diff.coarse" class="td-note">改动范围过大，按整段替换展示</div>
  </div>
</template>

<script setup>
/**
 * 单步改动的 diff 视图（数据来自后端 TextDiff.Result 的结构化行）。
 * <p>
 * 与工作区变更面板共用 --dcdr-code-* / --dcdr-diff-* 令牌，深底亮色在两套主题下都可读；
 * 旧的/新的行号并排两列，修改处一眼能定位到原文件行号。
 */
defineProps({
  /** {lines:[{type, oldNo, newNo, text, skipped}], added, removed, truncated, coarse} */
  diff: { type: Object, required: true }
})
</script>

<style scoped>
.td {
  max-height: 240px;
  overflow: auto;
  padding: 4px 0;
  background: var(--dcdr-code-bg);
  border: 1px solid var(--dcdr-code-border);
  border-radius: 6px;
  font-family: var(--dcdr-font-mono);
  font-size: var(--dcdr-fs-2xs);
  line-height: 1.6;
  color: var(--dcdr-code-fg);
}
.td::selection,
.td ::selection {
  background: var(--dcdr-code-selection);
  color: var(--dcdr-code-fg);
}
.td-row {
  display: grid;
  grid-template-columns: 38px 38px 16px minmax(0, 1fr);
  align-items: start;
  padding: 0 8px 0 0;
}
.td-no {
  padding: 0 6px 0 0;
  text-align: right;
  color: var(--dcdr-code-dim);
  user-select: none;
  white-space: nowrap;
  border-right: 1px solid var(--dcdr-code-border);
}
.td-sign {
  text-align: center;
  color: var(--dcdr-code-dim);
  user-select: none;
}
.td-text {
  padding-left: 2px;
  white-space: pre;
  min-width: 0;
}
.td-row.r-add .td-text,
.td-row.r-add .td-sign { color: var(--dcdr-diff-add-fg); background: var(--dcdr-diff-add-bg); }
.td-row.r-del .td-text,
.td-row.r-del .td-sign { color: var(--dcdr-diff-del-fg); background: var(--dcdr-diff-del-bg); }
.td-skip {
  padding: 3px 8px;
  text-align: center;
  font-size: var(--dcdr-fs-2xs);
  color: var(--dcdr-text-3);
  background: var(--dcdr-surface-2);
  border-top: 1px solid var(--dcdr-code-border);
  border-bottom: 1px solid var(--dcdr-code-border);
}
.td-note {
  padding: 4px 8px;
  font-size: var(--dcdr-fs-2xs);
  color: var(--dcdr-warning);
  border-top: 1px solid var(--dcdr-code-border);
}
</style>
