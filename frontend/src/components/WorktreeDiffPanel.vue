<template>
  <div class="wp">
    <p v-if="loading" class="wp-hint">加载 diff 中…</p>
    <p v-else-if="error" class="wp-error" role="alert">{{ error }}</p>
    <p v-else-if="!path" class="wp-hint">选择左侧改动文件查看 diff</p>
    <template v-else-if="diff">
      <p v-if="diff.note" class="wp-hint" role="status">{{ diff.note }}</p>
      <ArtifactDiff v-if="diff.lines && diff.lines.length" :lines="diff.lines" :path="path" mode="inline" />
      <p v-else-if="!diff.note" class="wp-hint">内容没有差异</p>
      <p v-if="diff.truncated && !diff.note" class="wp-hint">diff 过长，已截断显示</p>
    </template>
    <p v-else class="wp-hint">加载 diff 中…</p>
  </div>
</template>

<script setup>
/** Worktree 收尾弹窗的单文件 diff 预览：复用 ArtifactDiff / TextDiff 行结构。 */
import ArtifactDiff from '@/components/ArtifactDiff.vue'

defineProps({
  path: { type: String, default: '' },
  diff: { type: Object, default: null },
  loading: { type: Boolean, default: false },
  error: { type: String, default: '' }
})
</script>

<style scoped>
.wp { display: flex; flex-direction: column; min-height: 100%; min-width: 0; }
.wp-hint { margin: 8px 10px; font-size: var(--dcdr-fs-xs); line-height: 1.6; color: var(--dcdr-text-2); }
.wp-error { margin: 8px 10px; font-size: var(--dcdr-fs-xs); line-height: 1.6; color: var(--dcdr-danger); }
</style>
