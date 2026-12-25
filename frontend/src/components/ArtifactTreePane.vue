<template>
  <aside class="ap-tree" :class="{ collapsed }" aria-label="工作区文件">
    <SpaceTree
      v-show="!collapsed"
      :workspace-id="workspaceId"
      :active-path="activePath"
      filterable
      collapsible
      :show-size="false"
      @open-file="$emit('open-file', $event)"
      @collapse="collapsed = true"
    />
    <!-- 收起后留一条窄轨：展开入口不占预览区宽度，也与上方工具条同高对齐 -->
    <button
      v-if="collapsed"
      class="ap-tree-expand"
      type="button"
      title="展开文件目录"
      aria-label="展开文件目录"
      @click="collapsed = false"
    >
      <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"
           stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <path d="M9.5 6.5 15 12l-5.5 5.5" />
      </svg>
    </button>
  </aside>
</template>

<script setup>
/**
 * 产物面板左侧的工作区目录树（与整文件侧栏同一条 SpaceTree，逐层懒加载 + 已展开范围筛选）。
 * 收起用 v-show 而不是 v-if：展开状态与已加载的子目录留在组件里，再展开不用重拉。
 */
import { ref } from 'vue'
import SpaceTree from '@/components/SpaceTree.vue'

defineProps({
  workspaceId: { type: String, default: '' },
  activePath: { type: String, default: '' }
})
defineEmits(['open-file'])

const collapsed = ref(false)
</script>

<style scoped>
.ap-tree {
  flex: 0 0 200px;
  min-width: 0;
  min-height: 0;
  display: flex;
  background: var(--dcdr-surface);
}

.ap-tree.collapsed {
  flex: 0 0 20px;
  border-right: 1px solid var(--dcdr-border);
}

.ap-tree-expand {
  flex: none;
  width: 100%;
  height: 40px;
  display: grid;
  place-items: center;
  padding: 0;
  border: 0;
  border-radius: 0;
  background: transparent;
  color: var(--dcdr-text-3);
  cursor: pointer;
  transition: color var(--dcdr-dur) var(--dcdr-ease),
    background-color var(--dcdr-dur) var(--dcdr-ease);
}

.ap-tree-expand:hover {
  color: var(--dcdr-accent);
  background: var(--dcdr-hover);
}

.ap-tree-expand svg { width: 14px; height: 14px; }

@media (max-width: 640px) {
  .ap-tree { display: none; }
}
</style>
