<template>
  <el-drawer
    :model-value="modelValue"
    title="待我处理"
    size="400px"
    append-to-body
    @update:model-value="(v) => emit('update:modelValue', v)"
  >
    <div class="inbox">
      <div class="inbox-head">
        <p class="inbox-lead">这里只收需要你拍板才能继续的事：命令审批和待确认的计划。</p>
        <button class="inbox-refresh" type="button" :disabled="loading" @click="emit('refresh')">
          {{ loading ? '刷新中…' : '刷新' }}
        </button>
      </div>

      <ul v-if="items.length" class="inbox-list">
        <li v-for="item in items" :key="item.id">
          <button class="inbox-item" type="button" @click="emit('open', item)">
            <span class="inbox-tag" :class="item.type === 'exec_approval' ? 'is-approval' : 'is-plan'">
              {{ typeLabel(item.type) }}
            </span>
            <span class="inbox-main" :class="{ 'is-mono': item.type === 'exec_approval' }">{{ item.title }}</span>
            <span class="inbox-meta">
              <span class="inbox-sub">{{ item.subtitle }}</span>
              <span class="inbox-time">{{ fmtRelative(item.createdAt) }}</span>
            </span>
            <span class="inbox-go">去处理 →</span>
          </button>
        </li>
      </ul>

      <div v-else class="inbox-empty">
        <svg viewBox="0 0 24 24" fill="none" aria-hidden="true">
          <path d="M4.5 12.5V7a2 2 0 012-2h11a2 2 0 012 2v5.5" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" />
          <path d="M4.5 12.5a4 4 0 004 4h7a4 4 0 004-4" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" />
          <path d="M9.4 12.5h5.2" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" />
        </svg>
        <p class="inbox-empty-title">没有等你处理的事</p>
        <p class="inbox-empty-desc">{{ loading ? '正在查看…' : '命令审批与待确认的计划会出现在这里' }}</p>
      </div>
    </div>
  </el-drawer>
</template>

<script setup>
import { computed } from 'vue'
import { fmtRelative } from '@/utils/format'

const props = defineProps({
  modelValue: { type: Boolean, default: false },
  inbox: { type: Object, default: () => ({ count: 0, items: [] }) },
  loading: { type: Boolean, default: false }
})

const emit = defineEmits(['update:modelValue', 'open', 'refresh'])

const items = computed(() => (Array.isArray(props.inbox?.items) ? props.inbox.items : []))

function typeLabel(type) {
  return type === 'exec_approval' ? '待确认命令' : '待确认计划'
}
</script>

<style scoped>
.inbox { display: flex; flex-direction: column; gap: var(--dcdr-space-3); }
.inbox-head { display: flex; align-items: flex-start; justify-content: space-between; gap: var(--dcdr-space-3); }
.inbox-lead { margin: 0; font-size: var(--dcdr-fs-xs); line-height: var(--dcdr-lh-normal); color: var(--dcdr-text-3); }
.inbox-refresh {
  flex: none; padding: 2px 8px; border: 1px solid var(--dcdr-border); border-radius: var(--dcdr-radius-pill);
  background: transparent; color: var(--dcdr-text-2); font-size: var(--dcdr-fs-2xs); font-family: inherit; cursor: pointer;
  transition: color var(--dcdr-dur) var(--dcdr-ease), border-color var(--dcdr-dur) var(--dcdr-ease);
}
.inbox-refresh:hover:not(:disabled) { color: var(--dcdr-accent); border-color: var(--dcdr-accent-line); }
.inbox-refresh:disabled { opacity: 0.6; cursor: default; }
.inbox-list { list-style: none; margin: 0; padding: 0; display: flex; flex-direction: column; gap: 8px; }
.inbox-item {
  position: relative; width: 100%; display: flex; flex-direction: column; align-items: flex-start; gap: 6px;
  padding: 12px; text-align: left; font-family: inherit; cursor: pointer;
  border: 1px solid var(--dcdr-border); border-radius: var(--dcdr-radius-inner);
  background: var(--dcdr-surface-faint);
  transition: border-color var(--dcdr-dur) var(--dcdr-ease), background var(--dcdr-dur) var(--dcdr-ease);
}
.inbox-item:hover { border-color: var(--dcdr-accent-line); background: var(--dcdr-accent-wash); }
.inbox-item:focus-visible { outline: 2px solid var(--dcdr-accent); outline-offset: 2px; }
.inbox-tag {
  padding: 1px 8px; border-radius: var(--dcdr-radius-pill); font-size: var(--dcdr-fs-2xs);
  letter-spacing: var(--dcdr-ls-snug);
}
.inbox-tag.is-approval { color: var(--dcdr-warning); background: color-mix(in srgb, var(--dcdr-warning) 16%, transparent); }
.inbox-tag.is-plan { color: var(--dcdr-accent); background: var(--dcdr-accent-wash); }
.inbox-main {
  font-size: var(--dcdr-fs-sm); color: var(--dcdr-text-1); line-height: var(--dcdr-lh-snug);
  word-break: break-word; display: -webkit-box; -webkit-line-clamp: 4; -webkit-box-orient: vertical; overflow: hidden;
}
.inbox-main.is-mono { font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-xs); }
.inbox-meta { display: flex; align-items: center; gap: 8px; width: 100%; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
.inbox-sub { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.inbox-time { flex: none; font-family: var(--dcdr-font-mono); }
.inbox-go { font-size: var(--dcdr-fs-2xs); color: var(--dcdr-accent); }
.inbox-empty { display: flex; flex-direction: column; align-items: center; gap: 6px; padding: 56px 0 24px; text-align: center; color: var(--dcdr-text-3); }
.inbox-empty svg { width: 36px; height: 36px; color: var(--dcdr-text-3); opacity: 0.7; }
.inbox-empty-title { margin: 6px 0 0; font-size: var(--dcdr-fs-sm); color: var(--dcdr-text-2); }
.inbox-empty-desc { margin: 0; font-size: var(--dcdr-fs-xs); }
</style>
