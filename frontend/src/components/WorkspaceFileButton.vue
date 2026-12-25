<template>
  <button class="wfb" type="button" title="查看工作区文件（目录树 + 代码查看器）" @click="$emit('open')">
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7"
         stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
      <path d="M3.6 7.4C3.6 6.2 4.6 5.2 5.8 5.2H9.4L11.2 7.2H18.2C19.4 7.2 20.4 8.2 20.4 9.4V17.4C20.4 18.6 19.4 19.6 18.2 19.6H5.8C4.6 19.6 3.6 18.6 3.6 17.4V7.4Z" />
    </svg>
    <span>文件</span>
  </button>
</template>

<script setup>
/** 输入区工作台栏的「文件」入口：直接打开文件侧栏（目录树 + 页签 + Monaco），不必先打开某个改动 */
defineEmits(['open'])
</script>

<style scoped>
.wfb {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 28px;
  padding: 0 10px;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-pill);
  background: var(--dcdr-surface-faint);
  color: var(--dcdr-text-2);
  font-family: inherit;
  font-size: var(--dcdr-fs-xs);
  font-weight: var(--dcdr-fw-medium);
  cursor: pointer;
  transition: color var(--dcdr-dur) var(--dcdr-ease),
    border-color var(--dcdr-dur) var(--dcdr-ease),
    background-color var(--dcdr-dur) var(--dcdr-ease);
}

.wfb:hover {
  color: var(--dcdr-text-1);
  border-color: var(--dcdr-border-strong);
  background: var(--dcdr-hover);
}

.wfb svg { width: 14px; height: 14px; }
</style>
