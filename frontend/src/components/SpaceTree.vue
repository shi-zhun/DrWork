<template>
  <div class="st-col" :class="{ 'st-compact': filterable }">
    <div v-if="filterable" class="st-filter-bar">
      <input
        v-model="query"
        class="st-filter"
        type="search"
        placeholder="筛选文件"
        aria-label="筛选文件"
      />
      <button class="st-refresh" type="button" title="刷新目录" aria-label="刷新目录" @click="reload">↻</button>
      <button
        v-if="collapsible"
        class="st-refresh st-collapse"
        type="button"
        title="收起目录"
        aria-label="收起目录"
        @click="emit('collapse')"
      >
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"
             stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <path d="M14.5 6.5 9 12l5.5 5.5" />
        </svg>
      </button>
    </div>
    <div v-else class="st-col-head">
      <span>目录</span>
      <button class="st-refresh" type="button" @click="reload">刷新</button>
    </div>
    <div class="st-body">
      <div v-if="loading" class="st-hint">读取中…</div>
      <div
        v-for="row in displayRows"
        :key="row.path"
        class="st-row"
        :class="{ dir: row.dir, active: row.path === activePath }"
        :style="{ paddingLeft: 8 + row.depth * (filterable ? 12 : 14) + 'px' }"
        :title="row.path"
        @click="onRowClick(row)"
      >
        <span class="st-caret">{{ row.dir ? (expanded.has(row.path) ? '▾' : '▸') : '' }}</span>
        <svg v-if="row.dir" class="st-folder" viewBox="0 0 24 24" aria-hidden="true">
          <path d="M3.5 7.6c0-1 .8-1.8 1.8-1.8h3.6l2 2h7.8c1 0 1.8.8 1.8 1.8v8.6c0 1-.8 1.8-1.8 1.8H5.3c-1 0-1.8-.8-1.8-1.8V7.6Z" />
        </svg>
        <FileTypeIcon v-else-if="row.icon" :spec="row.icon" />
        <svg v-else class="st-ico" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
          <path d="M6.5 3.5h7l4 4v13h-11z" /><path d="M13.5 3.5v4h4" />
        </svg>
        <span class="st-name">{{ row.name }}</span>
        <span v-if="!row.dir && showSize" class="st-size">{{ fmtBytes(row.size) }}</span>
      </div>
      <div v-if="!loading && !displayRows.length" class="st-hint">{{ query.trim() ? '没有匹配的文件' : '空目录' }}</div>
      <div v-if="query.trim() && !loading && displayRows.length" class="st-hint st-hint-tip">仅筛选已展开的条目</div>
      <div v-if="truncated" class="st-hint">条目过多，只显示前 500 项</div>
    </div>
  </div>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { getWorkspaceTree } from '@/api/workspaces'
import { fmtBytes } from '@/utils/format'
import { fileTypeIconOf } from '@/utils/fileTypeIcon'
import FileTypeIcon from '@/components/FileTypeIcon.vue'

/**
 * 空间首页的目录树。
 *
 * <p>从 SpaceHomePanel 拆出来的：那个文件已经贴着 4.1 的组件行数上限，而树的展开状态、
 * 逐层懒加载、摊平渲染是一整套自洽的逻辑，放在页面里只是让页面更长。
 *
 * <p>为什么摊平而不是递归组件：树只有两层状态（展开集合 + 子项缓存），摊平后模板里没有递归，
 * 也不会有"递归组件里请求失败不知道挂在哪一层"的问题。
 */
const props = defineProps({
  workspaceId: { type: String, default: '' },
  /** 顶部改为「筛选文件」输入框 + 刷新图标（整文件侧栏用；空间主页保持原标题） */
  filterable: { type: Boolean, default: false },
  /** 是否在文件行右侧显示体积（侧栏目录树空间窄，不显示） */
  showSize: { type: Boolean, default: true },
  /** 当前打开的文件路径：目录树里高亮对应行 */
  activePath: { type: String, default: '' },
  /** 是否在筛选条末尾显示「收起目录」按钮（侧栏外层负责折叠后展示展开入口） */
  collapsible: { type: Boolean, default: false }
})

const emit = defineEmits(['open-file', 'collapse'])

const expanded = ref(new Set())
/** path -> Node[]，懒加载：展开一层查一层 */
const children = ref({})
const truncated = ref(false)
const loading = ref(false)
const rows = ref([])
const query = ref('')

/** 本地筛选只覆盖已加载（已展开）的条目：目录是逐层懒加载的，未展开目录下的文件前端并不认识。
 *  每行顺便挂上文件类型图标描述（WorkBuddy 风格的彩色类型图标），筛选与渲染共用一次计算。 */
const displayRows = computed(() => {
  const q = query.value.trim().toLowerCase()
  const list = rows.value.map((r) => ({ ...r, icon: r.dir ? null : fileTypeIconOf(r.path) }))
  if (!q) return list
  return list.filter((r) => r.name.toLowerCase().includes(q) || r.path.toLowerCase().includes(q))
})

function rebuildRows() {
  const out = []
  const walk = (path, depth) => {
    const list = children.value[path] || []
    for (const node of list) {
      out.push({ ...node, depth })
      if (node.dir && expanded.value.has(node.path)) walk(node.path, depth + 1)
    }
  }
  walk('', 0)
  rows.value = out
}

async function fetchDir(path) {
  const res = await getWorkspaceTree(props.workspaceId, path)
  children.value = { ...children.value, [path]: res?.entries || [] }
  if (path === '' && res?.truncated) truncated.value = true
}

async function reload() {
  if (!props.workspaceId) return
  loading.value = true
  try {
    children.value = {}
    expanded.value = new Set()
    truncated.value = false
    rows.value = []
    await fetchDir('')
    rebuildRows()
  } catch (e) {
    ElMessage.error(e?.message || '读取目录失败')
  } finally {
    loading.value = false
  }
}

async function onRowClick(row) {
  if (!row.dir) {
    emit('open-file', row.path)
    return
  }
  const set = new Set(expanded.value)
  if (set.has(row.path)) {
    set.delete(row.path)
  } else {
    set.add(row.path)
    if (!children.value[row.path]) {
      try {
        await fetchDir(row.path)
      } catch (e) {
        ElMessage.error(e?.message || '读取目录失败')
        set.delete(row.path)
      }
    }
  }
  expanded.value = set
  rebuildRows()
}

// 换空间才重拉；同一空间重复打开复用已有缓存（目录可能已变，用户有「刷新」）
watch(() => props.workspaceId, (id) => {
  query.value = ''
  if (id) reload()
}, { immediate: true })

defineExpose({ reload })
</script>

<style scoped>
.st-col {
  flex: 1.1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  min-height: 0;
  border-right: 1px solid var(--dcdr-border);
}

.st-col-head {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 12px;
  font-size: var(--dcdr-fs-xs);
  color: var(--dcdr-text-3);
  border-bottom: 1px solid var(--dcdr-border);
}

.st-refresh {
  margin-left: auto;
  border: 0;
  background: transparent;
  color: var(--dcdr-accent);
  font-size: var(--dcdr-fs-2xs);
  font-family: inherit;
  cursor: pointer;
  padding: 0;
}

.st-filter-bar {
  display: flex;
  align-items: center;
  gap: 6px;
  /* 与右侧预览头（.ap-toolbar / .wf-head）同高，避免左右两栏横线错位 */
  height: 40px;
  min-width: 0;
  padding: 0 8px 0 10px;
  border-bottom: 1px solid var(--dcdr-border);
}

.st-filter {
  flex: 1 1 0;
  width: 0;
  min-width: 0;
  height: 28px;
  padding: 0 9px;
  border: 1px solid var(--dcdr-border);
  border-radius: 7px;
  background: var(--dcdr-bg-subtle);
  color: var(--dcdr-text-1);
  font-family: inherit;
  font-size: var(--dcdr-fs-2xs);
  outline: none;
  transition: border-color var(--dcdr-dur) var(--dcdr-ease),
    background-color var(--dcdr-dur) var(--dcdr-ease);
}

.st-filter::placeholder { color: var(--dcdr-text-3); }
.st-filter:focus { border-color: var(--dcdr-accent-line); background: var(--dcdr-surface); }
.st-filter-bar .st-refresh {
  flex: none;
  margin-left: 0;
  width: 26px;
  height: 26px;
  display: grid;
  place-items: center;
  border-radius: 6px;
  font-size: var(--dcdr-fs-md);
  line-height: 1;
  color: var(--dcdr-text-2);
  transition: color var(--dcdr-dur) var(--dcdr-ease),
    background-color var(--dcdr-dur) var(--dcdr-ease);
}
.st-filter-bar .st-refresh:hover { color: var(--dcdr-accent); background: var(--dcdr-hover); }
.st-filter-bar .st-collapse { padding: 0; }
.st-filter-bar .st-collapse svg { width: 14px; height: 14px; }

.st-body { flex: 1; overflow: auto; padding: 6px 0; min-height: 0; }

.st-row {
  display: flex;
  align-items: center;
  gap: 6px;
  height: 24px;
  padding-right: 10px;
  cursor: pointer;
  font-size: var(--dcdr-fs-sm);
  color: var(--dcdr-text-2);
}

.st-compact .st-row { height: 26px; gap: 5px; font-size: var(--dcdr-fs-xs); }

.st-row:hover { background: var(--dcdr-hover); }
.st-row.active { background: var(--dcdr-active); color: var(--dcdr-text-1); }
.st-row.active .st-name { color: var(--dcdr-accent); }
.st-row.dir .st-name { color: var(--dcdr-text-1); }
.st-caret { flex: none; width: 9px; color: var(--dcdr-text-3); font-size: var(--dcdr-fs-2xs); text-align: center; }
.st-ico { flex: none; width: 16px; height: 16px; color: var(--dcdr-text-3); }
.st-folder {
  flex: none;
  width: 16px;
  height: 16px;
  fill: color-mix(in srgb, var(--dcdr-file-blue) 18%, transparent);
  stroke: var(--dcdr-file-blue);
  stroke-width: 1.6;
  stroke-linejoin: round;
}
.st-name { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.st-size { margin-left: auto; flex: none; font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
.st-hint { padding: 8px 12px; font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); }
.st-compact .st-hint { font-size: var(--dcdr-fs-2xs); }
.st-hint-tip { padding-top: 0; }
</style>
