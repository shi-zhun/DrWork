<template>
  <!-- Worktree 任务只读分支徽标（V4.2）：创建后分支锁定，只展示与复制，不提供切换入口 -->
  <button v-if="worktree" class="wb-badge" :class="{ cleaned: isWorktreeCleaned(worktree) }" type="button"
          :title="title" :aria-label="title" @click="copyBranch">
    <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7"
         stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
      <circle cx="6" cy="5" r="2" />
      <circle cx="18" cy="5" r="2" />
      <circle cx="12" cy="19" r="2" />
      <path d="M6 7v2a6 6 0 0 0 6 6M18 7v2a6 6 0 0 1-6 6" />
    </svg>
    <span class="wb-tag">Worktree</span>
    <span class="wb-name mono">{{ worktree.branch }}</span>
    <span v-if="worktree.status && worktree.status !== 'active'" class="wb-status" :class="'st-' + worktree.status">
      {{ worktreeStatusLabel(worktree.status) }}
    </span>
  </button>
</template>

<script setup>
/** Worktree 任务只读徽标：hover 显示基础分支/路径，点击复制分支名（WorkBuddy 口径）。 */
import { computed } from 'vue'
import { ElMessage } from 'element-plus'
import { isWorktreeCleaned, worktreeBranchTitle, worktreeStatusLabel } from '@/utils/worktree'

const props = defineProps({
  /** SessionDTO.worktree（非空才渲染） */
  worktree: { type: Object, default: null }
})

const title = computed(() => {
  const base = worktreeBranchTitle(props.worktree)
  const st = props.worktree?.status && props.worktree.status !== 'active'
    ? ` · ${worktreeStatusLabel(props.worktree.status)}` : ''
  return base ? `${base}${st}（点击复制分支名）` : 'Worktree 任务'
})

async function copyBranch() {
  const text = props.worktree?.branch
  if (!text) return
  try {
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(text)
      ElMessage.success('已复制分支名')
    } else {
      throw new Error('clipboard unavailable')
    }
  } catch {
    ElMessage.warning(`分支名：${text}`)
  }
}
</script>

<style scoped>
.wb-badge {
  display: inline-flex; align-items: center; gap: 6px; height: 28px; padding: 0 10px;
  max-width: 280px; cursor: pointer;
  border: 1px solid var(--dcdr-border); border-radius: var(--dcdr-radius-pill);
  background: var(--dcdr-surface-faint);
  color: var(--dcdr-text-2); font-size: var(--dcdr-fs-xs); font-weight: var(--dcdr-fw-medium);
  transition: color var(--dcdr-dur) var(--dcdr-ease), border-color var(--dcdr-dur) var(--dcdr-ease),
    background var(--dcdr-dur) var(--dcdr-ease);
}
.wb-badge:hover { color: var(--dcdr-text-1); border-color: var(--dcdr-accent-line); background: var(--dcdr-accent-wash); }
.wb-badge:focus-visible { outline: 2px solid var(--dcdr-accent-line); outline-offset: 1px; }
.wb-badge svg { width: 14px; height: 14px; flex: none; }
.wb-tag {
  flex: none; padding: 0 6px; border-radius: var(--dcdr-radius-pill);
  background: var(--dcdr-accent-wash); color: var(--dcdr-accent); font-size: var(--dcdr-fs-2xs);
}
.wb-name { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.wb-badge.cleaned { opacity: .55; }
.wb-status {
  flex: none; padding: 0 6px; border-radius: var(--dcdr-radius-pill);
  background: var(--dcdr-hover); color: var(--dcdr-text-2); font-size: var(--dcdr-fs-2xs);
}
.wb-status.st-merged { color: var(--dcdr-success); }
.mono { font-family: var(--dcdr-font-mono); }
</style>
