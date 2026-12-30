<template>
  <section class="brief" aria-label="今日简报">
    <div class="brief-head">
      <div class="brief-title-wrap">
        <span class="brief-title">今日简报</span>
        <span class="brief-date">{{ dateText }}</span>
      </div>
      <button class="brief-all" type="button" @click="emit('open-inbox')">
        待我处理 <b>{{ count }}</b>
      </button>
    </div>

    <div v-if="pendingPreview.length" class="brief-pending">
      <button
        v-for="item in pendingPreview"
        :key="item.id"
        class="brief-pending-item"
        type="button"
        @click="emit('open-inbox')"
      >
        <span class="brief-dot" aria-hidden="true" />
        <span class="brief-pending-text">{{ item.title }}</span>
        <span class="brief-pending-go">去处理 →</span>
      </button>
    </div>
    <p v-else class="brief-empty">
      <span class="brief-dot is-ok" aria-hidden="true" />
      没有等你拍板的事，今天可以放心推进。
    </p>

    <div class="brief-inspire">
      <span class="brief-kicker">每日灵感</span>
      <div class="brief-chips">
        <button
          v-for="(item, i) in inspirations"
          :key="i"
          class="brief-chip"
          type="button"
          @click="pick(item)"
        >
          {{ item.label }}
        </button>
      </div>
    </div>

  </section>
</template>

<script setup>
import { computed } from 'vue'

const props = defineProps({
  inbox: { type: Object, default: () => ({ count: 0, items: [] }) },
  sessions: { type: Array, default: () => [] },
  isAgent: { type: Boolean, default: false }
})

const emit = defineEmits(['open-inbox', 'open-session', 'send'])

const count = computed(() => props.inbox?.count || 0)
const pendingPreview = computed(() => (props.inbox?.items || []).slice(0, 2))
const recentSessions = computed(() => (props.sessions || []).filter((s) => s.id).slice(0, 2))

const dateText = computed(() =>
  new Date().toLocaleDateString('zh-CN', { month: 'long', day: 'numeric', weekday: 'short' })
)

const MODE_IDEAS = {
  chat: [
    '帮我把刚才的想法整理成一份方案',
    '检查一下我最近的工作，还有什么没做完',
    '帮我列一份今天的优先事项'
  ],
  agent: [
    '梳理这个目录最近改了什么',
    '把上次没跑完的构建继续跑通',
    '检查项目里有没有明显的待办与风险'
  ]
}

const TIME_IDEAS = {
  morning: ['把今天的待办拆成可执行的第一步', '看看有什么需要我提前准备'],
  afternoon: ['把今天的进展整理成简报', '帮我把还没收尾的事列出来'],
  evening: ['汇总今天的工作，给我一份日报', '回顾今天做了什么，明天先做什么'],
  night: ['把今天的关键结论记下来', '整理一份今天的工作小记']
}

function timeBucket(hour) {
  if (hour >= 5 && hour < 12) return 'morning'
  if (hour >= 12 && hour < 18) return 'afternoon'
  if (hour >= 18 && hour < 24) return 'evening'
  return 'night'
}

function clipTitle(title, max = 14) {
  const text = (title || '').trim()
  return text.length > max ? `${text.slice(0, max)}…` : text
}

const inspirations = computed(() => {
  const now = new Date()
  const pool = []
  const recent = recentSessions.value[0]
  if (recent) {
    pool.push({
      label: `继续「${clipTitle(recent.title, 12)}」`,
      kind: 'open',
      sessionId: recent.id
    })
  }
  pool.push(...TIME_IDEAS[timeBucket(now.getHours())].map((label) => ({ label, kind: 'send' })))
  pool.push(...(props.isAgent ? MODE_IDEAS.agent : MODE_IDEAS.chat).map((label) => ({ label, kind: 'send' })))
  // 按日期轮转起点：同一天内稳定，跨天会换一批，不反复抖动
  const seed = now.getFullYear() * 10000 + (now.getMonth() + 1) * 100 + now.getDate()
  const start = seed % pool.length
  const picked = []
  const seen = new Set()
  for (let i = 0; i < pool.length && picked.length < 2; i++) {
    const item = pool[(start + i) % pool.length]
    if (seen.has(item.label)) continue
    seen.add(item.label)
    picked.push(item)
  }
  return picked
})

function pick(item) {
  if (!item) return
  if (item.kind === 'open') emit('open-session', item.sessionId)
  else emit('send', item.label)
}
</script>

<style scoped>
.brief {
  margin-top: 18px;
  padding: 14px 16px 16px;
  text-align: left;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-card);
  background: var(--dcdr-surface-faint);
}
.brief-head { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
.brief-title-wrap { display: flex; align-items: baseline; gap: 8px; min-width: 0; }
.brief-title { font-size: var(--dcdr-fs-sm); font-weight: var(--dcdr-fw-semibold); color: var(--dcdr-text-1); }
.brief-date { font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
.brief-all {
  flex: none;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 2px 10px;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-pill);
  background: transparent;
  color: var(--dcdr-text-2);
  font-family: inherit;
  font-size: var(--dcdr-fs-2xs);
  cursor: pointer;
  transition: color var(--dcdr-dur) var(--dcdr-ease), border-color var(--dcdr-dur) var(--dcdr-ease);
}
.brief-all:hover { color: var(--dcdr-accent); border-color: var(--dcdr-accent-line); }
.brief-all b { color: var(--dcdr-warning); font-family: var(--dcdr-font-mono); }
.brief-pending { margin-top: 10px; display: flex; flex-direction: column; gap: 6px; }
.brief-pending-item {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  padding: 7px 10px;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-inner);
  background: var(--dcdr-surface);
  color: var(--dcdr-text-1);
  font-family: inherit;
  font-size: var(--dcdr-fs-xs);
  text-align: left;
  cursor: pointer;
  transition: border-color var(--dcdr-dur) var(--dcdr-ease), background var(--dcdr-dur) var(--dcdr-ease);
}
.brief-pending-item:hover { border-color: var(--dcdr-accent-line); background: var(--dcdr-accent-wash); }
.brief-dot {
  flex: none;
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: var(--dcdr-warning);
  box-shadow: 0 0 8px var(--dcdr-warning);
}
.brief-dot.is-ok { background: var(--dcdr-success); box-shadow: none; }
.brief-pending-text {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}
.brief-pending-go { flex: none; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-accent); }
.brief-empty {
  margin: 10px 0 0;
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: var(--dcdr-fs-xs);
  color: var(--dcdr-text-2);
}
.brief-inspire { margin-top: 12px; display: flex; align-items: flex-start; gap: 10px; }
.brief-kicker {
  flex: none;
  padding-top: 3px;
  font-size: var(--dcdr-fs-2xs);
  color: var(--dcdr-text-3);
  letter-spacing: var(--dcdr-ls-snug);
}
.brief-chips { display: flex; flex-wrap: wrap; gap: 6px; min-width: 0; }
.brief-chip {
  padding: 3px 10px;
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-pill);
  background: transparent;
  color: var(--dcdr-text-2);
  font-family: inherit;
  font-size: var(--dcdr-fs-2xs);
  cursor: pointer;
  transition: color var(--dcdr-dur) var(--dcdr-ease), border-color var(--dcdr-dur) var(--dcdr-ease), background var(--dcdr-dur) var(--dcdr-ease);
}
.brief-chip:hover { color: var(--dcdr-accent); border-color: var(--dcdr-accent-line); background: var(--dcdr-accent-wash); }
</style>
