<template>
  <div class="skill-view">
    <PageHeader title="技能" block>
      <template #subtitle>
        <p class="sub">
          按需加载的领域知识包：平时只把「简介」放进上下文，模型判断需要时才加载正文。
          技能可携带 references/assets/scripts，脚本只在隔离容器中执行（绝不在宿主直接运行）。
        </p>
      </template>
      <template #actions>
        <el-button @click="$emit('go-market')">技能市场</el-button>
        <el-button type="primary" @click="openImportDialog">导入技能包</el-button>
      </template>
    </PageHeader>

    <div class="toolbar">
      <el-input v-model="keyword" placeholder="搜索标识 / 名称 / 简介" clearable style="width:260px" />
      <el-select v-model="categoryFilter" placeholder="全部分类" clearable style="width:170px">
        <el-option v-for="c in CATEGORIES" :key="c.key" :label="c.label" :value="c.key" />
      </el-select>
      <el-select v-model="statusFilter" style="width:130px">
        <el-option label="全部状态" value="all" />
        <el-option label="已启用" value="enabled" />
        <el-option label="已停用" value="disabled" />
      </el-select>
      <!-- 按来源筛: 补全正文时通常只想看"市场引入的"那一批 -->
      <el-select v-model="originFilter" style="width:130px">
        <el-option label="全部来源" value="all" />
        <el-option label="市场引入" value="market" />
        <el-option label="本地自建" value="local" />
        <el-option label="内置" value="builtin" />
      </el-select>
      <span class="count">共 {{ filtered.length }} / {{ skills.length }} 个技能</span>
      <el-button text @click="load">刷新</el-button>
    </div>

    <el-alert
      v-if="scanErrors.length"
      class="scan-alert"
      type="warning"
      show-icon
      :title="`${scanErrors.length} 个技能文件解析失败，未进入列表`"
      :description="scanErrorText"
      @close="scanErrors = []"
    />

    <SkeletonState v-if="loading && !filtered.length" variant="table" :rows="6" :columns="5" />
    <el-table v-else :data="pagedSkills" class="skill-table">
      <el-table-column label="技能" min-width="250">
        <template #default="{ row }">
          <div class="sk-cell">
            <!-- 图标是外链(不存字节), 必须容忍加载失败 → 回落到首字母占位, 而不是留一个破图 -->
            <img
              v-if="row.iconUrl && !row.iconBroken"
              :src="row.iconUrl"
              class="sk-icon"
              alt=""
              @error="row.iconBroken = true"
            />
            <div v-else class="sk-icon sk-icon-ph">{{ (row.displayName || row.name || '?').charAt(0).toUpperCase() }}</div>
            <div class="sk-cell-main">
              <div class="sk-main">
                <!-- 待补全放最前: 它决定"这技能现在能不能用", 比"公开"这类属性更该先被看到 -->
                <el-tag v-if="row.instructionsPending" size="small" type="danger" effect="dark">待补全正文</el-tag>
                <span class="sk-name">{{ row.displayName || row.name }}</span>
                <el-tag v-if="row.isPublic" size="small" type="success">公开</el-tag>
                <el-tag v-if="row.hasExecutable" size="small" type="warning">需执行能力</el-tag>
              </div>
              <div class="sk-meta">
                <span class="sk-id">{{ row.name }}</span>
              </div>
            </div>
          </div>
        </template>
      </el-table-column>

      <el-table-column label="简介" min-width="260">
        <template #default="{ row }">
          <div class="sk-desc">{{ row.description || '—' }}</div>
        </template>
      </el-table-column>

      <el-table-column label="分类" width="120">
        <template #default="{ row }">
          <el-tag v-if="row.categoryId" size="small" effect="plain">{{ categoryLabel(row.categoryId) }}</el-tag>
          <span v-else class="muted">—</span>
        </template>
      </el-table-column>

      <el-table-column label="来源" width="170">
        <template #default="{ row }">
          <div class="sk-origin">
            <el-tag size="small" :type="skillOriginOf(row).type" effect="plain">{{ skillOriginOf(row).label }}</el-tag>
            <!-- 血缘标识直接摊开显示: 补全正文、核对内容时, 这是回到"原技能"的唯一线索 -->
            <div v-if="skillOriginOf(row).ref" class="sk-origin-ref" :title="skillOriginOf(row).ref">
              {{ skillOriginOf(row).ref }}
            </div>
            <!-- 补全正文用的地址: 直接从列表点走, 不必先打开技能读正文才发现有链接 -->
            <a
              v-if="row.sourceUrl"
              :href="safeHttpUrl(row.sourceUrl)"
              target="_blank"
              rel="noopener"
              class="sk-src"
              title="打开来源页复制正文"
            >来源页 ↗</a>
          </div>
        </template>
      </el-table-column>

      <el-table-column label="内容" width="120">
        <template #default="{ row }">
          <span class="muted">
            {{ row.resourcePaths?.length || 0 }} 个参考资源
          </span>
        </template>
      </el-table-column>

      <el-table-column label="依赖" width="140">
        <template #default="{ row }">
          <el-tooltip
            v-if="Array.isArray(row.missingTools) && row.missingTools.length"
            :content="`未注册: ${row.missingTools.join(', ')}`"
            placement="top"
          >
            <el-tag size="small" type="warning">缺 {{ row.missingTools.length }} 个依赖</el-tag>
          </el-tooltip>
          <span v-else-if="Array.isArray(row.missingTools)" class="muted">已就绪</span>
          <!-- 兼容旧数据无 missingTools: 只报数量，不妄下「已就绪」结论 -->
          <span v-else class="muted">{{ row.requiredTools?.length || 0 }} 个依赖</span>
        </template>
      </el-table-column>

      <el-table-column label="启用" width="90">
        <template #default="{ row }">
          <el-switch
            :model-value="row.enabled"
            :disabled="!row.editable"
            @change="(v) => toggleEnabled(row, v)"
          />
        </template>
      </el-table-column>

      <el-table-column label="更新时间" width="170">
        <template #default="{ row }">
          <span class="muted">{{ fmtDateTime(row.updatedAt) }}</span>
        </template>
      </el-table-column>

      <el-table-column label="操作" width="260" fixed="right">
        <template #default="{ row }">
          <el-button size="small" @click="openDetail(row)">查看</el-button>
          <el-button
            v-if="row.editable"
            size="small"
            :type="row.instructionsPending ? 'primary' : 'default'"
            @click="openEdit(row)"
          >{{ row.instructionsPending ? '去补全' : '编辑' }}</el-button>
          <el-button size="small" @click="doExport(row)">导出</el-button>
          <el-button
            size="small"
            type="danger"
            plain
            :disabled="!row.editable || row.source === 'builtin'"
            @click="doDelete(row)"
          >删除</el-button>
        </template>
      </el-table-column>
      <template #empty>
        <ErrorState v-if="loadError" :message="loadError" @retry="load" />
        <EmptyState v-else-if="skills.length" size="sm" icon="search"
                    title="没有匹配的技能" hint="换个关键字，或把分类 / 状态筛选清空" />
        <EmptyState v-else size="sm" icon="list" title="还没有技能"
                    hint="点右上角「导入技能包」，或去「技能市场」逛一圈" />
      </template>
    </el-table>

    <!-- 分页: 技能会越攒越多，列表不能一直往下拉 -->
    <div v-if="skillTotal > 0" class="pager">
      <el-pagination background layout="total, sizes, prev, pager, next" :total="skillTotal"
                     :page-sizes="[20, 50, 100]" v-model:page-size="skillPageSize"
                     v-model:current-page="skillPage" />
    </div>

    <!-- ===== 详情 ===== -->
    <el-dialog
      v-model="detailVisible"
      :title="detail?.displayName || detail?.name || '技能详情'"
      width="min(940px, 94vw)"
      top="6vh"
      class="skill-detail-dialog"
      @close="detailSeq++"
    >
      <div v-if="detail" v-loading="detailLoading" class="d-body">
        <div class="d-head">
          <div class="d-meta">
            <el-tag size="small" effect="plain">{{ detail.name }}</el-tag>
            <el-tag v-if="detail.categoryId" size="small">{{ categoryLabel(detail.categoryId) }}</el-tag>
            <el-tag v-if="detail.version" size="small" type="info">v{{ detail.version }}</el-tag>
            <el-tag :type="detail.enabled ? 'success' : 'info'" size="small">{{ detail.enabled ? '已启用' : '已停用' }}</el-tag>
            <el-tag v-if="detail.author" size="small" effect="plain">{{ detail.author }}</el-tag>
          </div>
          <p class="d-desc">{{ detail.description || '（无简介）' }}</p>
        </div>

        <el-alert
          v-if="detail.missingTools?.length"
          type="warning"
          :closable="false"
          show-icon
          :title="`依赖工具未注册：${detail.missingTools.join(', ')}`"
          description="相关能力暂不可用；其余知识部分仍可正常使用。"
        />
        <el-alert
          v-if="detail.hasExecutable"
          type="info"
          :closable="false"
          show-icon
          title="该技能声明需要可执行能力"
          description="技能脚本只在隔离容器中执行，不会在宿主直接运行；请确认所需运行环境已配置。"
        />

        <el-tabs v-model="detailTab" class="d-tabs">
          <el-tab-pane label="技能正文" name="instruction">
            <div class="d-panel">
              <div class="d-panel-bar">
                <span class="d-panel-title">SKILL.md</span>
                <el-button text size="small" :disabled="!detail.instructions"
                           @click="copyContent(detail.instructions, '技能正文')">复制</el-button>
              </div>
              <div class="d-scroll d-md" v-html="instructionsHtml"></div>
            </div>
          </el-tab-pane>
          <el-tab-pane :label="`参考资源 (${detail.resourcePaths?.length || 0})`" name="resources">
            <EmptyState v-if="!detail.resourcePaths?.length" size="sm" icon="file"
                        title="这个技能没有参考资源"
                        hint="参考资源是 SKILL.md 之外的补充材料，作者可以不放" />
            <div v-else class="res-layout">
              <div class="res-list" role="listbox" aria-label="参考资源列表">
                <button
                  v-for="p in detail.resourcePaths"
                  :key="p"
                  type="button"
                  class="res-item"
                  :class="{ active: activeResource === p }"
                  role="option"
                  :aria-selected="activeResource === p"
                  :title="p"
                  @click="activeResource = p"
                >
                  <span class="res-dir">{{ resPathParts(p).dir || '根目录' }}</span>
                  <span class="res-file">{{ resPathParts(p).file }}</span>
                </button>
              </div>
              <div class="d-panel res-panel">
                <div class="d-panel-bar">
                  <span class="d-panel-title" :title="activeResource">{{ activeResource || '—' }}</span>
                  <el-button text size="small" :disabled="!detail.resources?.[activeResource]"
                             @click="copyContent(detail.resources?.[activeResource] || '', '资源内容')">复制</el-button>
                </div>
                <div v-if="activeResourceIsMarkdown" class="d-scroll d-md" v-html="activeResourceHtml"></div>
                <pre v-else class="d-scroll d-pre">{{ detail.resources?.[activeResource] || '' }}</pre>
              </div>
            </div>
          </el-tab-pane>
        </el-tabs>
      </div>
      <template #footer>
        <el-button @click="closeDetail">关闭</el-button>
      </template>
    </el-dialog>

    <!-- ===== 导入技能包 ===== -->
    <el-dialog v-model="importVisible" title="导入技能包" width="640px">
      <el-alert
        type="info"
        :closable="false"
        show-icon
        title="技能包是整包 ZIP（SKILL.md + references/assets/scripts + 附属文件）"
        description="可用「导出」产出的格式；同名技能默认拒绝导入，勾选覆盖才会替换。"
        style="margin-bottom:12px"
      />
      <input
        ref="importFileInput"
        type="file"
        accept=".zip,application/zip"
        class="import-file"
        @change="onImportFileChange"
      />
      <div class="import-foot">
        <el-checkbox v-model="importOverwrite">同名时覆盖（会替换已有技能目录，慎用）</el-checkbox>
        <el-button text @click="clearImportFile">清空</el-button>
      </div>
      <template #footer>
        <el-button @click="importVisible = false">取消</el-button>
        <el-button type="primary" :loading="importing" @click="submitImport">导入</el-button>
      </template>
    </el-dialog>

    <SkillEditDialog v-model="editVisible" :skill="editRow" @saved="onEditSaved" />
  </div>
</template>

<script setup>
import { computed, ref, watch, onMounted } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  listSkills, getSkill, deleteSkill, setSkillEnabled,
  importSkillPackage, exportSkillPackage, extractMessage
} from '@/api'
import PageHeader from '@/components/PageHeader.vue'
import ErrorState from '@/components/ErrorState.vue'
import SkeletonState from '@/components/SkeletonState.vue'
import { useLoadError } from '@/composables/useLoadError'
import EmptyState from '@/components/EmptyState.vue'
import SkillEditDialog from '@/components/SkillEditDialog.vue'
import { useListQuery } from '@/composables/useListQuery'
import { useMarkdown } from '@/composables/useMarkdown'
import { copyText } from '@/composables/useCodeBlock'
import { fmtDateTime } from '@/utils/format'
import { safeHttpUrl } from '@/utils/url'
import { skillOriginOf, formatSkillErrors } from '@/utils/skillItem'

const props = defineProps({ editSkill: { type: String, default: '' } })
const emit = defineEmits(['go-market', 'update:editSkill'])

/**
 * 分类取值直接沿用技能市场的 13 个一级分类。
 * 好处是"本地自建的技能"和"市场引入的技能"落在同一个取值域里, 筛选与统计口径一致;
 * 同时允许 allow-create, 不强制用户接受这套分类。
 */
const CATEGORIES = [
  { key: 'office-efficiency', label: '办公效率' },
  { key: 'content-creation', label: '内容创作' },
  { key: 'dev-programming', label: '开发编程' },
  { key: 'data-analysis', label: '数据分析' },
  { key: 'design-media', label: '设计多媒体' },
  { key: 'ai-agent', label: 'AI Agent' },
  { key: 'knowledge-management', label: '知识管理' },
  { key: 'business-ops', label: '商业运营' },
  { key: 'education', label: '教育学习' },
  { key: 'professional', label: '行业专业' },
  { key: 'it-ops-security', label: 'IT 运维与安全' },
  { key: 'life-service', label: '生活服务' }
]

const loading = ref(false)
const { loadError, loadOk, loadFail } = useLoadError()
const skills = ref([])
const keyword = ref('')
const categoryFilter = ref('')
const statusFilter = ref('all')
const originFilter = ref('all')
const scanErrors = ref([])
const scanErrorText = computed(() => formatSkillErrors(scanErrors.value))
const editVisible = ref(false)
const editRow = ref(null)
let detailSeq = 0

const detailVisible = ref(false)
const detailLoading = ref(false)
const detail = ref(null)
const detailTab = ref('instruction')
const activeResource = ref('')

const { renderMarkdown } = useMarkdown()
const instructionsHtml = computed(() => renderMarkdown(detail.value?.instructions || ''))
const activeResourceIsMarkdown = computed(() => /\.(md|markdown)$/i.test(activeResource.value || ''))
const activeResourceHtml = computed(() => activeResourceIsMarkdown.value
  ? renderMarkdown(detail.value?.resources?.[activeResource.value] || '')
  : '')

function resPathParts(path) {
  const p = String(path || '')
  const idx = p.lastIndexOf('/')
  return idx < 0 ? { dir: '', file: p } : { dir: p.slice(0, idx + 1), file: p.slice(idx + 1) }
}

async function copyContent(text, label) {
  if (!text) return ElMessage.warning('没有可复制的内容')
  const ok = await copyText(text)
  if (ok) ElMessage.success(`${label}已复制`)
  else ElMessage.error('复制失败')
}

const importVisible = ref(false)
const importing = ref(false)
const importFile = ref(null)
const importFileInput = ref(null)
const importOverwrite = ref(false)

const filtered = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  return skills.value.filter((s) => {
    if (categoryFilter.value && s.categoryId !== categoryFilter.value) return false
    if (statusFilter.value === 'enabled' && !s.enabled) return false
    if (statusFilter.value === 'disabled' && s.enabled) return false
    if (originFilter.value !== 'all' && skillOriginOf(s).key !== originFilter.value) return false
    if (!kw) return true
    return [s.name, s.displayName, s.description].some((v) => (v || '').toLowerCase().includes(kw))
  })
})

/** 过滤后的结果再分页：技能列表是全量拉回的，筛选与翻页都在前端做 */
const {
  page: skillPage,
  pageSize: skillPageSize,
  items: pagedSkills,
  total: skillTotal
} = useListQuery(filtered, { pageSize: 20 })

function categoryLabel(key) {
  const c = CATEGORIES.find((x) => x.key === key)
  return c ? c.label : key
}

async function load() {
  loading.value = true
  try {
    const res = await listSkills()
    skills.value = res.items
    scanErrors.value = res.errors
    loadOk()
  } catch (e) {
    loadFail(e, '加载技能列表失败', skills.value.length > 0)
  } finally {
    loading.value = false
  }
}

async function openDetail(row) {
  const seq = ++detailSeq
  detailVisible.value = true
  detailLoading.value = true
  detail.value = null
  detailTab.value = 'instruction'
  try {
    const d = await getSkill(row.id)
    if (seq !== detailSeq) return
    detail.value = d
    activeResource.value = (d.resourcePaths || [])[0] || ''
  } catch (e) {
    if (seq !== detailSeq) return
    ElMessage.error(extractMessage(e) || '加载技能详情失败')
    detailVisible.value = false
  } finally {
    if (seq === detailSeq) detailLoading.value = false
  }
}

function closeDetail() {
  detailSeq++
  detailVisible.value = false
}

function openEdit(row) {
  editRow.value = row
  editVisible.value = true
}

function onEditSaved(saved) {
  ElMessage.success(`已保存：${saved?.displayName || saved?.name || '技能'}`)
  load()
}

/** 从市场「去补全」跳入（父容器 prop 或 URL ?edit=）时自动打开对应补全弹窗，消费后清掉防重复弹 */
function consumeEditTarget() {
  const url = new URL(window.location.href)
  const q = url.searchParams.get('edit')
  const name = props.editSkill || q || ''
  if (q) {
    url.searchParams.delete('edit')
    window.history.replaceState({}, '', url)
  }
  if (!name) return
  emit('update:editSkill', '')
  const row = skills.value.find((s) => s.name === name || s.id === name)
  if (!row || !row.editable) return ElMessage.warning(`技能「${name}」不存在或不可编辑`)
  openEdit(row)
}

async function toggleEnabled(row, enabled) {
  try {
    await setSkillEnabled(row.id, enabled)
    row.enabled = enabled
    ElMessage.success(enabled ? '已启用' : '已停用（不再进入技能目录）')
  } catch (e) {
    ElMessage.error(extractMessage(e) || '操作失败')
  }
}

async function doDelete(row) {
  try {
    await ElMessageBox.confirm(
      `确定删除技能「${row.displayName || row.name}」吗？该操作不可撤销。`,
      '删除技能',
      { type: 'warning' }
    )
  } catch {
    return
  }
  try {
    await deleteSkill(row.id)
    ElMessage.success('已删除')
    load()
  } catch (e) {
    ElMessage.error(extractMessage(e) || '删除失败')
  }
}

async function doExport(row) {
  try {
    const { blob, filename } = await exportSkillPackage(row.id)
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = filename || `${row.name}.zip`
    a.click()
    // 延迟释放: 立即 revoke 可能在下载尚未开始时断流；延迟兼顾释放内存与下载可用
    setTimeout(() => URL.revokeObjectURL(url), 1000)
  } catch (e) {
    ElMessage.error(extractMessage(e) || '导出失败')
  }
}

function openImportDialog() {
  importFile.value = null
  if (importFileInput.value) importFileInput.value.value = ''
  importOverwrite.value = false
  importVisible.value = true
}

function onImportFileChange(e) {
  importFile.value = e.target?.files?.[0] || null
}

function clearImportFile() {
  importFile.value = null
  if (importFileInput.value) importFileInput.value.value = ''
}

async function submitImport() {
  if (!importFile.value) return ElMessage.warning('请选择技能包 .zip 文件')
  if (!importFile.value.name.toLowerCase().endsWith('.zip')) return ElMessage.warning('技能包必须是 .zip 文件')

  importing.value = true
  try {
    const r = await importSkillPackage(importFile.value, importOverwrite.value)
    const extra = r.warnings?.length ? `（${r.warnings.length} 条提示，见下方）` : ''
    ElMessage.success(`${r.action === 'overwritten' ? '已覆盖' : '已导入'}：${r.name}${extra}`)
    // 告警用弹窗而不是 toast: "依赖工具缺失""以停用状态导入"这类信息必须被读到
    if (r.warnings?.length) {
      ElMessageBox.alert(r.warnings.map((w) => `· ${w}`).join('\n'), '导入提示', {
        confirmButtonText: '知道了'
      }).catch(() => {})
    }
    importVisible.value = false
    load()
  } catch (e) {
    ElMessage.error(extractMessage(e) || '导入失败')
  } finally {
    importing.value = false
  }
}

watch(() => props.editSkill, (v) => { if (v) consumeEditTarget() })
onMounted(async () => {
  await load()
  consumeEditTarget()
})
</script>

<style scoped>
.skill-view { flex: 1; overflow-y: auto; padding: var(--dcdr-space-7) var(--dcdr-space-8); background: var(--dcdr-bg-subtle); }
.sub { margin: 0; color: var(--dcdr-text-3); font-size: var(--dcdr-fs-sm); line-height: 1.6; max-width: 720px; }

.import-foot { display: flex; align-items: center; justify-content: space-between; margin-top: 10px; }
.import-file { display: block; width: 100%; color: var(--dcdr-text-2); }
.toolbar { display: flex; align-items: center; gap: var(--dcdr-space-3); margin-bottom: var(--dcdr-space-5); flex-wrap: wrap; }
.pager { display: flex; justify-content: flex-end; padding-top: 12px; }
.toolbar .count { color: var(--dcdr-text-3); font-size: var(--dcdr-fs-sm); margin-left: auto; }

.skill-table { background: var(--dcdr-surface); border-radius: 8px; }
.sk-cell { display: flex; align-items: flex-start; gap: 10px; }
.sk-cell-main { min-width: 0; }
.sk-icon { width: 32px; height: 32px; border-radius: 8px; object-fit: cover; flex-shrink: 0; }
.sk-icon-ph {
  background: linear-gradient(135deg, var(--dcdr-accent) 0%, var(--dcdr-accent-2) 100%);
  color: #fff; display: flex; align-items: center; justify-content: center;
  font-weight: var(--dcdr-fw-semibold); font-size: var(--dcdr-fs-sm);
}
/* wrap: 前面多了「待补全正文」标签, 不换行会把后面的名称/标签挤出去 */
.sk-main { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.sk-name { font-weight: var(--dcdr-fw-medium); }
.sk-meta { display: flex; align-items: center; gap: 8px; margin-top: 2px; }
.sk-id { color: var(--dcdr-text-3); font-size: var(--dcdr-fs-xs); font-family: var(--dcdr-font-mono); }
.sk-src { font-size: var(--dcdr-fs-xs); color: var(--dcdr-accent); text-decoration: none; white-space: nowrap; }
.sk-src:hover { text-decoration: underline; }

/* 来源列: 标签 + 血缘标识 + 来源页链接, 三行竖排 —— 挤在一行会让长标识把列撑爆 */
.sk-origin { display: flex; flex-direction: column; align-items: flex-start; gap: 4px; }
.sk-origin-ref {
  max-width: 100%;
  font-size: var(--dcdr-fs-xs);
  color: var(--dcdr-text-3);
  font-family: var(--dcdr-font-mono);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.sk-desc { color: var(--dcdr-text-2); font-size: var(--dcdr-fs-sm); line-height: 1.5; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; }
.muted { color: var(--dcdr-text-3); font-size: var(--dcdr-fs-sm); }

.d-body { display: flex; flex-direction: column; gap: var(--dcdr-space-4); }
.d-head {
  padding: var(--dcdr-space-4);
  border: 1px solid var(--dcdr-border);
  border-radius: var(--dcdr-radius-inner);
  background: var(--dcdr-surface-2);
}
.d-meta { display: flex; gap: 6px; flex-wrap: wrap; align-items: center; margin-bottom: var(--dcdr-space-2); }
.d-desc { margin: 0; color: var(--dcdr-text-2); font-size: var(--dcdr-fs-sm); line-height: var(--dcdr-lh-normal); }

.d-tabs :deep(.el-tabs__header) { margin-bottom: var(--dcdr-space-4); }
.d-tabs :deep(.el-tabs__nav-wrap::after) { height: 1px; background: var(--dcdr-border); }
.d-tabs :deep(.el-tabs__item) {
  height: 36px;
  line-height: 36px;
  font-size: var(--dcdr-fs-sm);
  color: var(--dcdr-text-3);
}
.d-tabs :deep(.el-tabs__item:hover) { color: var(--dcdr-text-1); }
.d-tabs :deep(.el-tabs__item.is-active) { color: var(--dcdr-text-1); font-weight: var(--dcdr-fw-medium); }
.d-tabs :deep(.el-tabs__active-bar) { height: 2px; border-radius: 2px; background: var(--dcdr-accent); }

.scan-alert { margin-bottom: var(--dcdr-space-4); }
.d-panel { display: flex; flex-direction: column; min-width: 0; overflow: hidden; border: 1px solid var(--dcdr-border); border-radius: var(--dcdr-radius-inner); background: var(--dcdr-bg-subtle); }
.d-panel-bar { display: flex; align-items: center; justify-content: space-between; gap: var(--dcdr-space-3); padding: 6px 10px 6px 14px; background: var(--dcdr-surface-2); border-bottom: 1px solid var(--dcdr-border); }
.d-panel-title { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-xs); color: var(--dcdr-text-3); }
.d-scroll { max-height: 52vh; min-height: 280px; overflow-y: auto; }
.d-pre { margin: 0; padding: var(--dcdr-space-5) var(--dcdr-space-6); font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-xs); line-height: 1.7; white-space: pre-wrap; word-break: break-word; color: var(--dcdr-text-1); background: transparent; }

/* 参考资源：左侧文件列表 + 右侧内容面板（资源多时不再把标签挤成多行） */
.res-layout { display: grid; grid-template-columns: 220px minmax(0, 1fr); gap: var(--dcdr-space-4); align-items: stretch; }
.res-list { display: flex; flex-direction: column; gap: 2px; max-height: 52vh; overflow-y: auto; padding: var(--dcdr-space-1); border: 1px solid var(--dcdr-border); border-radius: var(--dcdr-radius-inner); background: var(--dcdr-surface-2); }
.res-item { display: flex; flex-direction: column; align-items: flex-start; gap: 1px; width: 100%; padding: 7px 10px; border: 0; border-radius: 7px; background: transparent; color: var(--dcdr-text-2); text-align: left; cursor: pointer; font-family: inherit; transition: background-color 0.15s var(--dcdr-ease), color 0.15s var(--dcdr-ease); }
.res-item:hover { background: var(--dcdr-hover); color: var(--dcdr-text-1); }
.res-item.active { background: var(--dcdr-active); box-shadow: inset 2px 0 0 var(--dcdr-accent); }
.res-dir, .res-file { max-width: 100%; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-family: var(--dcdr-font-mono); }
.res-dir { font-size: var(--dcdr-fs-2xs); color: var(--dcdr-text-3); }
.res-file { font-size: var(--dcdr-fs-xs); }
.res-item.active .res-file { color: var(--dcdr-accent-soft); font-weight: var(--dcdr-fw-medium); }

/* 正文 Markdown 排版：沿用对话正文的阅读行高，但按弹窗阅读区收窄层级 */
.d-md { padding: var(--dcdr-space-6) var(--dcdr-space-7); color: var(--dcdr-text-1); font-size: var(--dcdr-fs-sm); line-height: var(--dcdr-lh-normal); word-break: break-word; }
.d-md :deep(h1) { margin: 0 0 var(--dcdr-space-4); padding-bottom: var(--dcdr-space-2); border-bottom: 1px solid var(--dcdr-border); font-size: var(--dcdr-fs-xl); line-height: var(--dcdr-lh-tight); font-weight: var(--dcdr-fw-semibold); }
.d-md :deep(h2) { margin: var(--dcdr-space-7) 0 var(--dcdr-space-2); font-size: var(--dcdr-fs-lg); line-height: var(--dcdr-lh-tight); font-weight: var(--dcdr-fw-semibold); }
.d-md :deep(h3) { margin: var(--dcdr-space-6) 0 6px; font-size: var(--dcdr-fs-md); line-height: var(--dcdr-lh-tight); font-weight: var(--dcdr-fw-semibold); }
.d-md :deep(h4) { margin: var(--dcdr-space-5) 0 4px; font-size: var(--dcdr-fs-sm); font-weight: var(--dcdr-fw-semibold); color: var(--dcdr-text-2); }
.d-md :deep(p) { margin: var(--dcdr-space-2) 0; }
.d-md :deep(ul), .d-md :deep(ol) { margin: var(--dcdr-space-2) 0; padding-left: 22px; }
.d-md :deep(li) { margin: 4px 0; }
.d-md :deep(li > p) { margin: 2px 0; }
.d-md :deep(a) { color: var(--dcdr-accent-soft); text-decoration: none; }
.d-md :deep(a:hover) { color: var(--dcdr-accent); text-decoration: underline; }
.d-md :deep(code) { padding: 2px 6px; border-radius: 5px; background: var(--dcdr-surface-2); color: var(--dcdr-text-1); font-family: var(--dcdr-font-mono); font-size: var(--dcdr-fs-xs); }
.d-md :deep(pre) { margin: var(--dcdr-space-3) 0; padding: var(--dcdr-space-5) var(--dcdr-space-6); overflow-x: auto; border: 1px solid var(--dcdr-code-border); border-radius: 8px; background: var(--dcdr-code-bg); color: var(--dcdr-code-fg); }
.d-md :deep(pre code) { padding: 0; background: transparent; color: inherit; font-size: var(--dcdr-fs-xs); }
.d-md :deep(blockquote) { margin: var(--dcdr-space-3) 0; padding: var(--dcdr-space-2) var(--dcdr-space-4); border-left: 3px solid var(--dcdr-accent-line); border-radius: 0 6px 6px 0; background: var(--dcdr-accent-wash); color: var(--dcdr-text-2); }
.d-md :deep(.table-wrap) { overflow-x: auto; margin: var(--dcdr-space-3) 0; }
.d-md :deep(table) { width: max-content; min-width: 100%; border-collapse: collapse; font-size: var(--dcdr-fs-xs); }
.d-md :deep(th), .d-md :deep(td) { padding: 6px 10px; border: 1px solid var(--dcdr-border); text-align: left; }
.d-md :deep(th) { background: var(--dcdr-surface-2); color: var(--dcdr-text-2); font-weight: var(--dcdr-fw-medium); }
.d-md :deep(hr) { margin: var(--dcdr-space-6) 0; border: 0; border-top: 1px solid var(--dcdr-border); }
.d-md :deep(img) { max-width: 100%; border-radius: 8px; }

@media (max-width: 720px) {
  .res-layout { grid-template-columns: 1fr; }
  .res-list { max-height: 180px; }
  .d-scroll { max-height: 46vh; min-height: 220px; }
}
</style>
