<template>
  <!-- 空间 Git 分支徽标（V4.2）：展示当前分支 + 脏标记；点击打开切换器（含新建分支）。
       Git 仓显示当前分支；非 Git 空间显示「初始化 Git」入口；部署未开启时不渲染。 -->
  <span v-if="showBadge" class="git-badge-wrap">
    <button v-if="isRepo" class="git-badge" type="button" :title="badgeTip" :aria-label="badgeTip"
            @click="openSwitcher">
      <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7"
           stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <circle cx="6" cy="5" r="2" />
        <circle cx="6" cy="19" r="2" />
        <circle cx="18" cy="8" r="2" />
        <path d="M6 7v10M6 12c0-2.5 2-4 5-4h3" />
      </svg>
      <span class="git-name mono">{{ label }}</span>
      <span v-if="dirty" class="git-dirty" :title="summary">{{ counts.total }}</span>
    </button>
    <!-- 非 Git 空间也给出口：点击初始化仓库后即可选择/创建分支，避免「看不到分支入口」 -->
    <button v-else class="git-badge git-init" type="button" :title="initTip" :aria-label="initTip"
            @click="initOpen = true">
      <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7"
           stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
        <circle cx="6" cy="5" r="2" />
        <circle cx="6" cy="19" r="2" />
        <circle cx="18" cy="8" r="2" />
        <path d="M6 7v10M6 12c0-2.5 2-4 5-4h3" />
      </svg>
      <span class="git-name">初始化 Git</span>
    </button>
    <GitInitDialog
      v-if="initOpen"
      :workspace-id="workspaceId"
      @close="initOpen = false"
      @inited="onInited"
    />
    <GitBranchSwitcher
      v-if="switcherOpen"
      :workspace-id="workspaceId"
      :status="status"
      @close="switcherOpen = false"
      @switched="onSwitched"
    />
  </span>
</template>

<script setup>
/**
 * 分支徽标（挂载在空间会话输入区工具条 / 空间主页头部）。
 *
 * <p>自动刷新时机（WorkBuddy 口径：任务执行中实时显示当前分支）：
 * 挂载 / 切空间 / refreshKey 变化 / 每轮对话结束（streaming true→false）/ 切换成功后 / 窗口重新获得焦点。
 * 不轮询：每次刷新都是一次 git 子进程，轮询会给大仓库制造无谓开销。
 */
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { getGitStatus } from '@/api/workspaces'
import GitBranchSwitcher from '@/components/GitBranchSwitcher.vue'
import GitInitDialog from '@/components/GitInitDialog.vue'
import { branchLabel, dirtyCounts, dirtySummary, isDirty } from '@/utils/gitBranch'

const props = defineProps({
  workspaceId: { type: String, default: '' },
  /** 部署级能力标记（WorkspaceDTO.gitAvailable）；false 时不请求接口、不渲染 */
  gitAvailable: { type: Boolean, default: false },
  /** 外部触发的刷新信号（空间设置改动 / 会话切换等） */
  refreshKey: { type: Number, default: 0 },
  /** 流式状态：true→false 表示一轮对话结束，工具可能改动了工作区，重拉分支状态 */
  streaming: { type: Boolean, default: false },
  /** 侧栏等狭小区域：非 Git 空间不显示「初始化 Git」，避免每个普通空间都多一行；输入区保留入口 */
  hideInit: { type: Boolean, default: false },
  /**
   * 是否当前激活空间。侧栏每个空间都挂着一个徽标，若所有徽标都响应刷新信号，
   * 每次切会话/一轮结束会同时打 N 个 git/status（每个还会起 git 子进程）；
   * 只有当前空间需要跟随外部刷新，其余只在挂载时拉一次。
   */
  active: { type: Boolean, default: true }
})

const emit = defineEmits(['switched'])

const status = ref(null)
const switcherOpen = ref(false)
const initOpen = ref(false)
let loadSeq = 0

const isRepo = computed(() => status.value?.gitRepo === true)
// 状态接口成功返回即渲染：Git 仓显示当前分支，非 Git 空间显示「初始化 Git」入口
const showBadge = computed(() =>
  props.gitAvailable && !!props.workspaceId && !!status.value
  && (isRepo.value || !props.hideInit)
)
const initTip = '此空间还不是 Git 仓库，点击初始化 Git 后即可选择/创建分支'
const label = computed(() => branchLabel(status.value))
const dirty = computed(() => isDirty(status.value))
const counts = computed(() => dirtyCounts(status.value))
const summary = computed(() => dirtySummary(status.value))
const badgeTip = computed(() => {
  const base = `当前分支：${label.value}`
  return dirty.value ? `${base}；未提交改动：${summary.value}` : `${base}（工作区干净）`
})

async function loadStatus() {
  if (!props.gitAvailable || !props.workspaceId) {
    status.value = null
    return
  }
  const seq = ++loadSeq
  try {
    const res = await getGitStatus(props.workspaceId)
    if (seq === loadSeq) status.value = res
  } catch {
    // 开关关闭 / 接口暂不可用：保留上一次状态，不弹错误打断对话
  }
}

function openSwitcher() {
  if (!props.workspaceId || !status.value?.gitRepo) return
  switcherOpen.value = true
}

function onSwitched(result) {
  emit('switched', result)
  loadStatus()
}

function onInited(result) {
  emit('switched', result)
  loadStatus()
}

/**
 * 窗口重新获得焦点时的刷新：只刷新当前空间，并且同一空间 15 秒内只打一次
 * （侧栏徽标与输入区徽标同时挂在同一空间上，共享节流表避免各发一份）。
 */
const FOCUS_REFRESH_THROTTLE_MS = 15000
const lastFocusRefreshAt = new Map()
function onWindowFocus() {
  if (document.visibilityState === 'hidden' || !props.active) return
  const now = Date.now()
  if (now - (lastFocusRefreshAt.get(props.workspaceId) || 0) < FOCUS_REFRESH_THROTTLE_MS) return
  lastFocusRefreshAt.set(props.workspaceId, now)
  loadStatus()
}

watch(() => [props.workspaceId, props.gitAvailable], loadStatus)
watch(() => [props.refreshKey, props.active], ([key, active], [prevKey, prevActive]) => {
  if (!active) return
  // 只有当前空间跟随外部刷新；激活项切换时补拉一次当前空间
  if (!prevActive || key !== prevKey) loadStatus()
})
watch(() => props.streaming, (now, was) => {
  if (props.active && was && !now) loadStatus()
})

onMounted(() => {
  loadStatus()
  window.addEventListener('focus', onWindowFocus)
})
onBeforeUnmount(() => window.removeEventListener('focus', onWindowFocus))
</script>

<style scoped>
.git-badge-wrap { display: inline-flex; align-items: center; min-width: 0; }
.git-badge {
  display: inline-flex; align-items: center; gap: 6px; height: 28px; padding: 0 10px;
  border: 1px solid var(--dcdr-border); border-radius: var(--dcdr-radius-pill);
  background: var(--dcdr-surface-faint);
  color: var(--dcdr-text-2); font-size: var(--dcdr-fs-xs); font-weight: var(--dcdr-fw-medium);
  cursor: pointer; max-width: 240px;
  transition: color var(--dcdr-dur) var(--dcdr-ease), border-color var(--dcdr-dur) var(--dcdr-ease),
    background var(--dcdr-dur) var(--dcdr-ease);
}
.git-badge:hover { color: var(--dcdr-text-1); border-color: var(--dcdr-accent-line); background: var(--dcdr-accent-wash); }
.git-init { border-style: dashed; color: var(--dcdr-text-3); }
.git-badge:focus-visible { outline: 2px solid var(--dcdr-accent-line); outline-offset: 1px; }
.git-badge svg { width: 14px; height: 14px; flex: none; }
.git-name { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.git-dirty {
  flex: none; min-width: 16px; padding: 0 5px; border-radius: var(--dcdr-radius-pill);
  background: var(--dcdr-warning); color: var(--dcdr-text-inverse);
  font-size: var(--dcdr-fs-2xs); font-weight: var(--dcdr-fw-semibold); line-height: 16px; text-align: center;
}
.mono { font-family: var(--dcdr-font-mono); }
</style>
