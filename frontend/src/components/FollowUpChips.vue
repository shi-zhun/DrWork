<template>
  <!-- 一轮结束后出现的追问建议：只填入草稿、不自动发送。
       Agent 会改文件/跑命令，建议里可能藏着用户还没决定要下的指令，先让他看一眼再发。 -->
  <div v-if="items.length" class="follow-up-chips" role="list" aria-label="追问建议">
    <button
      v-for="text in items"
      :key="text"
      type="button"
      class="follow-up-chip"
      role="listitem"
      :title="text"
      @click="$emit('pick', text)"
    >{{ text }}</button>
  </div>
</template>

<script setup>
defineProps({
  /** 建议文案；空数组时不渲染、不占位 */
  items: { type: Array, default: () => [] }
})
defineEmits(['pick'])
</script>

<style scoped>
.follow-up-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 10px;
}

/* 单行不换行 + 省略号：后端已限长，这里只防极端语言/字号下的溢出 */
.follow-up-chip {
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  padding: 5px 12px;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-pill);
  background: var(--dcdr-bg-subtle);
  color: var(--dcdr-text-2);
  font-size: var(--dcdr-fs-sm);
  line-height: 1.5;
  cursor: pointer;
  transition: 0.15s ease;
  transition-property: var(--dcdr-transition-props);
}

.follow-up-chip:hover,
.follow-up-chip:focus-visible {
  border-color: var(--dcdr-accent-line);
  color: var(--dcdr-accent);
  background: var(--dcdr-accent-wash);
}
</style>
