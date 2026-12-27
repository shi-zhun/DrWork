<template>
  <button class="wf-btn" type="button" title="Worktree 收尾：查看改动 / 提交 / 合并 / 清理"
          aria-label="Worktree 收尾" @click="$emit('click')">
    收尾
  </button>
</template>

<script setup>
/** V4.2 worktree-finish: 输入区工具条的「收尾」入口（cleaned 状态由父组件隐藏）。 */
defineEmits(['click'])
</script>

<style scoped>
.wf-btn {
  flex: none; height: 28px; padding: 0 10px; border-radius: var(--dcdr-radius-pill);
  border: 1px solid var(--dcdr-border); background: var(--dcdr-surface-faint);
  color: var(--dcdr-text-2); font-size: var(--dcdr-fs-xs); font-weight: var(--dcdr-fw-medium);
  cursor: pointer;
  transition: color var(--dcdr-dur) var(--dcdr-ease), border-color var(--dcdr-dur) var(--dcdr-ease),
    background var(--dcdr-dur) var(--dcdr-ease);
}
.wf-btn:hover { color: var(--dcdr-text-1); border-color: var(--dcdr-accent-line); background: var(--dcdr-accent-wash); }
.wf-btn:focus-visible { outline: 2px solid var(--dcdr-accent-line); outline-offset: 1px; }
</style>
