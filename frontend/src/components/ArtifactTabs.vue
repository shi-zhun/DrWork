<template>
  <div v-if="ids.length" class="at-bar">
    <div
      v-for="id in ids"
      :key="id"
      class="at-tab"
      :class="{ on: id === activeId }"
      role="button"
      tabindex="0"
      @click="$emit('select', id)"
      @keydown.enter.self="$emit('select', id)"
    >
      <span class="at-name">{{ nameOf(id) }}</span>
      <button class="at-x" type="button" aria-label="关闭标签" @click.stop="$emit('close', id)">×</button>
    </div>
    <button class="at-close-all" type="button" @click="$emit('close-all')">全部关闭</button>
  </div>
</template>

<script setup>
/**
 * 产物面板的标签条。
 * <p>单独拆出来是因为 ArtifactPanel 已经贴着 components ≤ 400 行的硬上限，
 * 而 tab 条是里面最独立的一块（只管"列出来 + 选中 + 关掉"）。
 */
const props = defineProps({
  /** 当前会话可见的 tab id 列表 */
  ids: { type: Array, default: () => [] },
  activeId: { type: String, default: '' },
  /** 当前会话的产物清单，用来把 id 还原成文件名 */
  items: { type: Array, default: () => [] }
})

defineEmits(['select', 'close', 'close-all'])

function nameOf(id) {
  const hit = props.items.find((a) => a.id === id)
  return hit ? hit.name : (id.split('::').pop() || id)
}
</script>

<style scoped>
/* 与 WorkspaceFileTabs 同一套观感：圆角上贴的卡片式页签，不再用竖线分隔 + 下划线 */
.at-bar {
  flex: 0 0 auto;
  display: flex;
  align-items: stretch;
  height: 36px;
  min-width: 0;
  padding: 0 8px 0 6px;
  background: var(--dcdr-bg-subtle);
  border-bottom: 1px solid var(--dcdr-border);
  overflow-x: auto;
  overflow-y: hidden;
  scrollbar-width: thin;
}

.at-tab {
  flex: none;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  max-width: 200px;
  margin-top: 4px;
  padding: 0 4px 0 12px;
  border: 1px solid transparent;
  border-bottom: none;
  border-radius: 7px 7px 0 0;
  color: var(--dcdr-text-3);
  font-size: var(--dcdr-fs-xs);
  cursor: pointer;
  white-space: nowrap;
  transition: background-color var(--dcdr-dur) var(--dcdr-ease),
    color var(--dcdr-dur) var(--dcdr-ease);
}

.at-tab:hover { background: var(--dcdr-hover); color: var(--dcdr-text-1); }
.at-tab.on {
  background: var(--dcdr-surface);
  border-color: var(--dcdr-border);
  color: var(--dcdr-text-1);
}

.at-name { overflow: hidden; text-overflow: ellipsis; max-width: 140px; }

.at-x {
  width: 20px;
  height: 20px;
  flex: 0 0 20px;
  border: 0;
  border-radius: 5px;
  background: transparent;
  color: var(--dcdr-text-3);
  cursor: pointer;
  font-size: var(--dcdr-fs-sm);
  line-height: 1;
  transition: color var(--dcdr-dur) var(--dcdr-ease),
    background-color var(--dcdr-dur) var(--dcdr-ease);
}

.at-x:hover { background: var(--dcdr-hover); color: var(--dcdr-text-1); }

.at-close-all {
  margin-left: auto;
  align-self: center;
  flex: none;
  padding: 3px 9px;
  border: 0;
  border-radius: 6px;
  background: transparent;
  color: var(--dcdr-accent);
  font-size: var(--dcdr-fs-xs);
  font-family: inherit;
  cursor: pointer;
  white-space: nowrap;
}

.at-close-all:hover { background: var(--dcdr-accent-wash); }
</style>
