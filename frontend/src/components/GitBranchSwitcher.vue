<template>
  <!-- Teleport 到 body：侧栏 .sidebar 有 contain: layout，会截留 fixed 定位 -->
  <!-- 导致弹窗被压缩在 288px 侧栏宽度内，这里必须脱离侧栏容器 -->
  <Teleport to="body">
  <div class="gs-mask" @click.self="$emit('close')">
    <div class="gs-dialog" role="dialog" aria-modal="true" aria-label="切换分支">
      <div class="gs-head">
        <h3>{{ confirmTarget ? '确认切换' : '切换分支' }}</h3>
        <button class="gs-close" type="button" aria-label="关闭" @click="$emit('close')">×</button>
      </div>

      <GitCheckoutConfirm
        v-if="confirmTarget"
        :status="status || { clean: true, changes: [] }"
        :target="confirmTarget"
        :busy="busy"
        :server-error="errorMsg"
        @cancel="cancelConfirm"
        @confirm="onConfirm"
      />

      <template v-else>
        <p class="gs-tip">
          当前分支：<b class="mono">{{ currentName || '未知' }}</b>。
          切换会改动该空间目录的工作区文件，并影响绑定此空间的会话。
        </p>
        <div class="gs-tools">
          <input v-model="keyword" class="gs-search" type="text" placeholder="搜索本地 / 远程分支"
                 aria-label="搜索分支" autocomplete="off" />
          <button class="gs-refresh" type="button" :disabled="loading || refreshing" @click="loadBranches(true)">
            {{ refreshing ? '刷新中…' : '刷新远端' }}
          </button>
        </div>
        <div class="gs-create">
          <input v-model="newName" class="gs-search" type="text" placeholder="输入新分支名，如 feature/login"
                 aria-label="新分支名" autocomplete="off" :disabled="busy" @keyup.enter="doCreate" />
          <button class="gs-btn gs-create-btn" type="button"
                  :disabled="busy || !!validateBranchDraft(newName)" @click="doCreate">新建分支</button>
        </div>
        <p class="gs-tip">新分支基于当前 <b class="mono">{{ currentName || 'HEAD' }}</b> 创建并立即切换；未提交改动会保留。</p>
        <p v-if="createError" class="gs-error" role="alert">{{ createError }}</p>
        <p v-if="fetchError" class="gs-warn" role="status">{{ fetchError }}</p>
        <p v-if="loadError" class="gs-error" role="alert">{{ loadError }}</p>

        <div class="gs-list" role="listbox" aria-label="分支列表">
          <p v-if="loading" class="gs-empty">加载分支中…</p>
          <template v-else-if="branches">
            <div class="gs-section">本地分支</div>
            <button v-for="name in filtered.local" :key="'l-' + name" class="gs-item"
                    :class="{ active: name === currentName }" type="button"
                    :disabled="busy || name === currentName" @click="selectLocal(name)">
              <span class="gs-item-name mono">{{ name }}</span>
              <span v-if="name === currentName" class="gs-cur">当前</span>
            </button>
            <p v-if="!filtered.local.length" class="gs-empty">没有匹配的本地分支</p>

            <div class="gs-section">远程分支</div>
            <button v-for="b in filtered.remote" :key="'r-' + b.fullName" class="gs-item"
                    type="button" :disabled="busy" @click="selectRemote(b)">
              <span class="gs-item-name mono">{{ b.fullName }}</span>
              <span v-if="hasLocalNameConflict(branches, b.name)" class="gs-cur gs-cur-warn">本地同名</span>
            </button>
            <p v-if="!filtered.remote.length" class="gs-empty">没有匹配的远程分支</p>
            <p v-if="branches.truncated" class="gs-tip">分支过多，已截断显示，请用搜索缩小范围</p>
          </template>
        </div>

        <p v-if="errorMsg" class="gs-error" role="alert">{{ errorMsg }}</p>
        <p v-if="busy" class="gs-tip" role="status">切换中…</p>
        <div class="gs-actions">
          <button class="gs-btn" type="button" @click="$emit('close')">关闭</button>
        </div>
      </template>
    </div>
  </div>
  </Teleport>
</template>

<script setup>
/**
 * 空间分支切换弹窗：本地/远程分支列表 + 搜索 + 刷新远端（WorkBuddy 口径）。
 * 干净工作区直接切换；脏工作区或远程同名冲突进入 GitCheckoutConfirm 确认面板。
 */
import { computed, onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { checkoutGitBranch, createGitBranch, getGitBranches } from '@/api/workspaces'
import { extractMessage } from '@/api/http'
import {
  buildCheckoutPayload,
  filterBranches,
  hasLocalNameConflict,
  validateBranchDraft
} from '@/utils/gitBranch'
import GitCheckoutConfirm from '@/components/GitCheckoutConfirm.vue'

const props = defineProps({
  workspaceId: { type: String, required: true },
  /** 打开弹窗时的空间 Git 状态（脏判断与提交面板文件列表都来自它） */
  status: { type: Object, default: null }
})
const emit = defineEmits(['close', 'switched'])

const branches = ref(null)
const loading = ref(false)
const refreshing = ref(false)
const loadError = ref('')
const fetchError = ref('')
const keyword = ref('')
const busy = ref(false)
const confirmTarget = ref(null)
const errorMsg = ref('')
const newName = ref('')
const createError = ref('')

const currentName = computed(() => props.status?.branch || branches.value?.current || '')
const filtered = computed(() => filterBranches(branches.value, keyword.value))

async function loadBranches(refresh = false) {
  if (refresh) {
    refreshing.value = true
    fetchError.value = ''
  } else {
    loading.value = true
    loadError.value = ''
  }
  try {
    const res = await getGitBranches(props.workspaceId, refresh)
    branches.value = res
    if (refresh && res?.fetchError) fetchError.value = res.fetchError
  } catch (e) {
    const msg = extractMessage(e) || '加载分支失败'
    if (refresh) fetchError.value = msg
    else loadError.value = msg
  } finally {
    loading.value = false
    refreshing.value = false
  }
}

function selectLocal(name) {
  if (!name || name === currentName.value || busy.value) return
  errorMsg.value = ''
  if (props.status?.clean === false) {
    confirmTarget.value = { targetType: 'local', name, remote: null, needLocalName: false }
    return
  }
  doCheckout(buildCheckoutPayload({ targetType: 'local', name }))
}

function selectRemote(b) {
  if (!b || busy.value) return
  errorMsg.value = ''
  const conflict = hasLocalNameConflict(branches.value, b.name)
  if (props.status?.clean === false || conflict) {
    confirmTarget.value = { targetType: 'remote', name: b.name, remote: b.remote, needLocalName: conflict }
    return
  }
  doCheckout(buildCheckoutPayload({ targetType: 'remote', name: b.name, remote: b.remote }))
}

function cancelConfirm() {
  confirmTarget.value = null
  errorMsg.value = ''
}

function onConfirm(form) {
  const t = confirmTarget.value
  if (!t) return
  const payload = buildCheckoutPayload({
    targetType: t.targetType,
    name: t.name,
    remote: t.remote,
    localName: form.localName || '',
    dirtyStrategy: form.dirtyStrategy,
    commitMessage: form.commitMessage,
    commitPaths: form.commitPaths
  })
  doCheckout(payload)
}

async function doCreate() {
  const invalid = validateBranchDraft(newName.value)
  if (invalid) {
    createError.value = invalid
    return
  }
  if (busy.value) return
  busy.value = true
  createError.value = ''
  errorMsg.value = ''
  try {
    const res = await createGitBranch(props.workspaceId, newName.value.trim())
    ElMessage.success(`已创建并切换到 ${res.branch}`)
    emit('switched', res)
    emit('close')
  } catch (e) {
    createError.value = extractMessage(e) || '创建分支失败'
  } finally {
    busy.value = false
  }
}

async function doCheckout(payload) {
  if (busy.value) return
  busy.value = true
  errorMsg.value = ''
  try {
    const res = await checkoutGitBranch(props.workspaceId, payload)
    const extra = res.committed ? '（已提交并切换）' : res.stashed ? '（已 Stash 并切换）' : ''
    ElMessage.success(`已切换到 ${res.branch}${extra}`)
    emit('switched', res)
    emit('close')
  } catch (e) {
    const msg = extractMessage(e) || '切换失败'
    errorMsg.value = msg
    // 确认面板内联展示错误；直接切换没有面板承载，补一条 toast
    if (!confirmTarget.value) ElMessage.error(msg)
  } finally {
    busy.value = false
  }
}

onMounted(() => loadBranches(false))
</script>

<style scoped>
.gs-mask {
  position: fixed; inset: 0; background: var(--dcdr-mask);
  display: flex; align-items: center; justify-content: center; z-index: var(--dcdr-z-modal);
}
.gs-dialog {
  width: min(600px, 92vw); max-height: 82vh; overflow: auto; box-sizing: border-box;
  background: var(--dcdr-surface); border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-card); box-shadow: var(--dcdr-shadow-pop); padding: 18px 20px;
}
.gs-head { display: flex; align-items: center; justify-content: space-between; margin-bottom: 6px; }
.gs-head h3 { margin: 0; font-size: var(--dcdr-fs-md); color: var(--dcdr-text-1); }
.gs-close {
  border: none; background: transparent; font-size: var(--dcdr-fs-xl); cursor: pointer;
  color: var(--dcdr-text-3); line-height: 1;
}
.gs-close:hover { color: var(--dcdr-text-1); }
.gs-tip { margin: 6px 0 10px; font-size: var(--dcdr-fs-xs); line-height: 1.6; color: var(--dcdr-text-2); }
.gs-tools { display: flex; gap: 8px; margin-bottom: 8px; }
.gs-create { display: flex; gap: 8px; margin-bottom: 4px; }
.gs-create-btn { padding: 0 14px; }
.gs-search {
  flex: 1; min-width: 0; height: 32px; padding: 0 10px; box-sizing: border-box;
  border: 1px solid var(--dcdr-border); border-radius: var(--dcdr-radius-inner);
  background: var(--dcdr-surface-2); color: var(--dcdr-text-1); font-size: var(--dcdr-fs-sm);
}
.gs-refresh, .gs-btn {
  flex: none; height: 32px; padding: 0 12px; border-radius: var(--dcdr-radius-inner);
  border: 1px solid var(--dcdr-border); background: var(--dcdr-surface-2);
  color: var(--dcdr-text-1); font-size: var(--dcdr-fs-xs); cursor: pointer;
}
.gs-refresh:hover, .gs-btn:hover { border-color: var(--dcdr-accent-line); }
.gs-refresh:disabled { opacity: .55; cursor: default; }
.gs-search:focus-visible, .gs-refresh:focus-visible, .gs-btn:focus-visible,
.gs-item:focus-visible, .gs-close:focus-visible { outline: 2px solid var(--dcdr-accent-line); outline-offset: 1px; }
.gs-warn { margin: 4px 0 8px; font-size: var(--dcdr-fs-xs); line-height: 1.5; color: var(--dcdr-warning); }
.gs-error { margin: 6px 0 0; font-size: var(--dcdr-fs-xs); line-height: 1.5; color: var(--dcdr-danger); }
.gs-list {
  display: flex; flex-direction: column; gap: 4px; max-height: 46vh; overflow: auto;
  padding: 6px; border: 1px solid var(--dcdr-border); border-radius: var(--dcdr-radius-inner);
  background: var(--dcdr-surface-faint);
}
.gs-section {
  margin: 6px 4px 2px; font-size: var(--dcdr-fs-2xs); font-weight: var(--dcdr-fw-semibold);
  color: var(--dcdr-text-3); letter-spacing: .02em;
}
.gs-item {
  display: flex; align-items: center; justify-content: space-between; gap: 8px;
  min-height: 32px; padding: 4px 8px; border-radius: var(--dcdr-radius-inner); border: none;
  background: transparent; color: var(--dcdr-text-1); font-size: var(--dcdr-fs-sm);
  text-align: left; cursor: pointer;
  transition: background var(--dcdr-dur) var(--dcdr-ease), color var(--dcdr-dur) var(--dcdr-ease);
}
.gs-item:hover:not(:disabled) { background: var(--dcdr-accent-wash); color: var(--dcdr-accent); }
.gs-item.active { background: var(--dcdr-hover); cursor: default; color: var(--dcdr-text-2); }
.gs-item:disabled { cursor: default; opacity: .75; }
.gs-item-name { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; min-width: 0; }
.gs-cur {
  flex: none; padding: 1px 7px; border-radius: var(--dcdr-radius-pill);
  background: var(--dcdr-accent-wash); color: var(--dcdr-accent); font-size: var(--dcdr-fs-2xs);
}
.gs-cur-warn { background: var(--dcdr-hover); color: var(--dcdr-warning); }
.gs-empty { margin: 0; padding: 4px 6px; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); }
.gs-actions { display: flex; justify-content: flex-end; margin-top: 12px; }
.mono { font-family: var(--dcdr-font-mono); }
</style>
