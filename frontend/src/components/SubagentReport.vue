<template>
  <div class="sr" :class="{ 'sr-failed': effect.failed }">
    <div class="sr-line">
      <span class="sr-k">结论</span>
      <div class="sr-conclusion">{{ effect.conclusion || '（无结论）' }}</div>
    </div>
    <div v-if="effect.changes?.length" class="sr-line">
      <span class="sr-k">改动</span>
      <div class="sr-list">
        <span v-for="(c, i) in effect.changes" :key="i" class="sr-item sr-path">{{ c }}</span>
      </div>
    </div>
    <div v-if="effect.unresolved?.length" class="sr-line">
      <span class="sr-k">未完成</span>
      <div class="sr-list">
        <span v-for="(u, i) in effect.unresolved" :key="i" class="sr-item">{{ u }}</span>
      </div>
    </div>
    <div v-if="effect.execution || effect.stats" class="sr-meta">
      <span v-if="effect.execution">{{ effect.execution }}</span>
      <span v-if="effect.stats">{{ effect.stats }}</span>
    </div>
  </div>
</template>

<script setup>
/** 子智能体结案报告的结构化卡片：结论 / 改动清单 / 未完成 / 统计（来自 toolEffect 解析，不编造字段） */
defineProps({
  effect: { type: Object, required: true }
})
</script>

<style scoped>
.sr { display: flex; flex-direction: column; gap: 6px; }
.sr-failed { border-left: 2px solid var(--dcdr-danger); padding-left: 8px; }
.sr-line { display: flex; gap: 8px; font-size: var(--dcdr-fs-xs); line-height: 1.55; }
.sr-k { flex: none; width: 3.5em; color: var(--dcdr-text-3); }
.sr-conclusion {
  min-width: 0;
  color: var(--dcdr-text-2);
  white-space: pre-wrap;
  word-break: break-word;
}
.sr-failed .sr-conclusion { color: var(--dcdr-danger); }
.sr-list { display: flex; flex-direction: column; gap: 2px; min-width: 0; }
.sr-item { color: var(--dcdr-text-2); word-break: break-word; }
.sr-path { font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-2xs); }
.sr-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 12px;
  padding-top: 4px;
  border-top: 1px solid var(--dcdr-border);
  font-size: var(--dcdr-fs-2xs);
  color: var(--dcdr-text-3);
  font-variant-numeric: tabular-nums;
}
</style>
