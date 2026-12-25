<template>
  <div class="wft" role="tablist" aria-label="打开的文件">
    <div
      v-for="p in tabs"
      :key="p"
      class="wft-tab"
      :class="{ active: p === active }"
    >
      <button
        class="wft-label"
        type="button"
        role="tab"
        :aria-selected="p === active"
        :title="p"
        @click="$emit('select', p)"
      >{{ fileNameOf(p) }}</button>
      <button
        class="wft-x"
        type="button"
        title="关闭页签"
        aria-label="关闭页签"
        @click.stop="$emit('close', p)"
      >×</button>
    </div>
    <span class="wft-grow"></span>
    <slot name="actions" />
  </div>
</template>

<script setup>
/**
 * 整文件侧栏顶部的多文件页签条（参考 IDE / WorkBuddy：打开的文件横向排队，可关闭）。
 * 宽度不够时横向滚动，不挤压右侧面板操作按钮。
 */
import { fileNameOf } from '@/utils/artifact'

defineProps({
  /** 已打开的文件路径（相对空间根） */
  tabs: { type: Array, default: () => [] },
  active: { type: String, default: '' }
})
defineEmits(['select', 'close'])
</script>

<style scoped>
.wft {
  flex: none;
  display: flex;
  align-items: stretch;
  gap: 0;
  height: 36px;
  min-width: 0;
  padding: 0 8px 0 6px;
  background: var(--dcdr-bg-subtle);
  border-bottom: 1px solid var(--dcdr-border);
  overflow-x: auto;
  overflow-y: hidden;
  scrollbar-width: thin;
}

.wft-tab {
  flex: none;
  display: inline-flex;
  align-items: center;
  max-width: 190px;
  margin-top: 4px;
  border: 1px solid transparent;
  border-bottom: none;
  border-radius: 7px 7px 0 0;
  color: var(--dcdr-text-3);
}

.wft-tab:hover { background: var(--dcdr-hover); color: var(--dcdr-text-1); }

.wft-tab.active {
  background: var(--dcdr-surface);
  border-color: var(--dcdr-border);
  color: var(--dcdr-text-1);
}

.wft-label {
  min-width: 0;
  height: 100%;
  padding: 0 4px 0 10px;
  border: 0;
  background: transparent;
  color: inherit;
  font-family: inherit;
  font-size: var(--dcdr-fs-xs);
  line-height: 32px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  cursor: pointer;
}

.wft-x {
  flex: none;
  width: 20px;
  height: 20px;
  margin-right: 3px;
  border: 0;
  border-radius: 5px;
  background: transparent;
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-sm);
  line-height: 1;
  cursor: pointer;
  transition: color var(--dcdr-dur) var(--dcdr-ease),
    background-color var(--dcdr-dur) var(--dcdr-ease);
}

.wft-x:hover { color: var(--dcdr-text-1); background: var(--dcdr-hover); }

.wft-grow { flex: 1 0 8px; }
</style>
