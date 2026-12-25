<template>
  <div
    v-if="active"
    class="wf-mask"
    :class="{ docked: dockOpen }"
    @click.self="close"
  >
    <ArtifactDockResizer
      v-if="dockOpen"
      :width="dockWidth"
      :min="dockMin"
      :max="dockMax"
      @resize="setDockWidth"
    />

    <aside ref="panelEl" class="wf-panel" tabindex="-1" role="dialog" aria-modal="true"
           :aria-label="`查看文件 ${fileName || ''}`">
      <WorkspaceFileTabs
        :tabs="tabs"
        :active="activePath"
        @select="onSelectTab"
        @close="closeTab"
      >
        <template #actions>
          <button class="wf-icon wf-close" type="button" title="关闭（Esc）" aria-label="关闭" @click="close">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"
                 stroke-linecap="round" aria-hidden="true">
              <path d="M6 6l12 12M18 6L6 18" />
            </svg>
          </button>
        </template>
      </WorkspaceFileTabs>

      <div class="wf-main">
        <!-- 目录树复用空间主页的 SpaceTree（逐层懒加载）；筛选只覆盖已展开条目 -->
        <aside class="wf-tree" aria-label="工作区文件">
          <SpaceTree
            :workspace-id="workspaceId"
            :active-path="activePath"
            filterable
            :show-size="false"
            @open-file="onTreeOpen"
          />
        </aside>

        <WorkspaceFileEditorPane
          v-if="activePath"
          :workspace-id="workspaceId"
          :path="activePath"
          :line="targetLine"
        />
        <div v-else class="wf-empty">
          <p>从左侧目录树选择文件查看</p>
        </div>
      </div>
    </aside>
  </div>
</template>

<script setup>
/**
 * 右侧「文件」侧栏：多页签 + 工作区目录树 + 只读 Monaco 查看器（参考 WorkBuddy / IDE 侧栏）。
 *
 * <p>与产物面板 ArtifactPanel 互斥：同一时刻右侧只留一个抽屉，避免两份遮罩/两个停靠右边距叠加。
 * 宽屏（≥1200px）复用 useArtifactDock + ArtifactDockResizer 的停靠口径与 --artifact-dock-w；
 * 窄屏保持遮罩抽屉，Esc 关闭。打开文件 / 切页签只换 activePath，单文件读取与动作在 EditorPane 内。
 */
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import ArtifactDockResizer from '@/components/ArtifactDockResizer.vue'
import SpaceTree from '@/components/SpaceTree.vue'
import WorkspaceFileTabs from '@/components/WorkspaceFileTabs.vue'
import WorkspaceFileEditorPane from '@/components/WorkspaceFileEditorPane.vue'
import { useArtifactDock } from '@/composables/useArtifactDock'
import { useArtifactStore } from '@/stores/artifacts'
import { fileNameOf } from '@/utils/artifact'

const props = defineProps({
  visible: { type: Boolean, default: false },
  workspaceId: { type: String, default: '' },
  /** 外部（工具步骤 / 变更面板）要求打开的文件 */
  path: { type: String, default: '' },
  /** 打开后定位的行号（1-based）；0 表示文件头 */
  line: { type: Number, default: 0 }
})
const emit = defineEmits(['update:visible'])

const artifactStore = useArtifactStore()
const panelEl = ref(null)
const tabs = ref([])
const activePath = ref('')
const targetLine = ref(0)
let tabsWorkspace = ''

const active = computed(() => props.visible && !!props.workspaceId)
const fileName = computed(() => fileNameOf(activePath.value))

// 带目录树需要比产物面板宽一些；停靠机制与 --artifact-dock-w 仍共用，宽度独立存储
const {
  dockOpen,
  width: dockWidth,
  minWidth: dockMin,
  maxWidth: dockMax,
  setWidth: setDockWidth
} = useArtifactDock(computed(() => active.value), {
  minWidth: 520,
  maxWidth: 960,
  defaultWidth: 700,
  storageKey: 'dcdr-file-sidebar-w',
  // 带目录树需要更宽；1366 笔记本等宽度直接走遮罩抽屉（不挤对话区），足够宽才停靠
  breakpoint: 1400,
  reservedLeftWidth: 620
})

function resetForWorkspace() {
  if (tabsWorkspace === props.workspaceId) return
  tabsWorkspace = props.workspaceId
  tabs.value = []
  activePath.value = ''
  targetLine.value = 0
}

function openTab(path, line = 0) {
  if (!path) return
  if (!tabs.value.includes(path)) tabs.value = [...tabs.value, path]
  activePath.value = path
  targetLine.value = Number(line) || 0
}

function onTreeOpen(path) {
  openTab(path, 0)
}

function onSelectTab(path) {
  if (!tabs.value.includes(path)) return
  activePath.value = path
  targetLine.value = 0
}

function closeTab(path) {
  const idx = tabs.value.indexOf(path)
  if (idx < 0) return
  const next = tabs.value.filter((p) => p !== path)
  tabs.value = next
  if (activePath.value !== path) return
  if (!next.length) {
    activePath.value = ''
    targetLine.value = 0
    return
  }
  activePath.value = next[Math.min(idx, next.length - 1)]
  targetLine.value = 0
}

function close() {
  emit('update:visible', false)
}

function onKeydown(e) {
  if (e.key === 'Escape' && active.value) {
    e.stopPropagation()
    close()
  }
}

// 打开文件时收起产物面板；产物面板打开时收起本侧栏 —— 右侧只留一个抽屉
watch(
  () => props.visible,
  async (on) => {
    if (on) {
      if (artifactStore.open) artifactStore.open = false
      document.addEventListener('keydown', onKeydown)
      await nextTick()
      // 停靠模式不抢焦点：用户可能还要接着在对话里输入
      if (!dockOpen.value && active.value) panelEl.value?.focus()
    } else {
      document.removeEventListener('keydown', onKeydown)
    }
  },
  { immediate: true }
)

watch(
  () => artifactStore.open,
  (open) => {
    if (open && props.visible) close()
  }
)

// 外部打开请求（工具步骤 / 变更面板）追加或激活页签并定位行号；页签切换只改内部 activePath
watch(
  () => [props.visible, props.workspaceId, props.path, props.line],
  () => {
    if (!props.visible || !props.workspaceId) return
    resetForWorkspace()
    if (props.path) openTab(props.path, props.line)
  },
  { immediate: true }
)

onBeforeUnmount(() => {
  document.removeEventListener('keydown', onKeydown)
})
</script>

<style scoped>
.wf-mask {
  position: fixed;
  inset: 0;
  z-index: var(--dcdr-z-modal);
  background: var(--dcdr-mask);
  display: flex;
  justify-content: flex-end;
}

.wf-panel {
  width: min(900px, 96vw);
  height: 100%;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  background: var(--dcdr-bg-subtle);
  border-left: 1px solid var(--dcdr-border-strong);
  box-shadow: var(--dcdr-shadow-pop);
}

.wf-panel:focus { outline: none; }

.wf-main {
  flex: 1;
  min-height: 0;
  display: flex;
  align-items: stretch;
  overflow: hidden;
}

.wf-tree {
  flex: 0 0 200px;
  min-width: 0;
  min-height: 0;
  display: flex;
  background: var(--dcdr-surface);
}

.wf-icon {
  width: 28px;
  height: 28px;
  display: grid;
  place-items: center;
  border: 1px solid transparent;
  border-radius: 7px;
  background: transparent;
  color: var(--dcdr-text-2);
  cursor: pointer;
  transition: color var(--dcdr-dur) var(--dcdr-ease),
    background-color var(--dcdr-dur) var(--dcdr-ease),
    border-color var(--dcdr-dur) var(--dcdr-ease);
}

.wf-icon:hover {
  color: var(--dcdr-text-1);
  background: var(--dcdr-hover);
  border-color: var(--dcdr-border);
}

.wf-icon svg { width: 15px; height: 15px; }

.wf-close {
  flex: none;
  align-self: center;
  margin-left: 4px;
}

.wf-empty {
  flex: 1;
  min-width: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 32px;
  text-align: center;
  font-size: var(--dcdr-fs-sm);
  color: var(--dcdr-text-3);
  background: var(--dcdr-bg-subtle);
}

.wf-empty p { margin: 0; }

@media (max-width: 640px) {
  .wf-tree { display: none; }
}

/* ===== 宽屏停靠：与 ArtifactPanel 同一套口径（见 ArtifactDockResizer.vue） ===== */
/* 提权 .wf-mask.wf-mask.docked，避免基础 .wf-mask 的 fixed/inset 规则在注入顺序上把它盖回来 */
:global(.wf-mask.wf-mask.docked) {
  position: fixed;
  top: var(--dcdr-header-h);
  right: 0;
  bottom: 0;
  left: auto;
  width: var(--artifact-dock-w, 520px);
  display: flex;
  justify-content: flex-end;
  background: transparent;
  pointer-events: none;
}

:global(.wf-mask.docked .wf-panel) {
  width: 100%;
  height: 100%;
  margin-left: auto;
  pointer-events: auto;
  box-shadow: var(--dcdr-shadow-pop);
}

:global(.chat-mode:has(.wf-mask.docked) .chat-area),
:global(.tc-mode:has(.wf-mask.docked) .tc-main) {
  margin-right: var(--artifact-dock-w, 520px);
  transition: margin-right var(--dcdr-dur) var(--dcdr-ease);
}
</style>
