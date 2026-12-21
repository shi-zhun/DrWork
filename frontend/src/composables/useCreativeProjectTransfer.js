import { ref } from 'vue'
import { ElMessage } from 'element-plus'
import { exportProject, importProject, extractMessage } from '@/api'
import { downloadBlob } from '@/utils/zip'

/**
 * 创作项目整包导出 / 导入。
 * <p>
 * 导出走后端 `/api/projects/{id}/export`：整项目（全部生成记录 + 提示词/参数 + 参考图 + 结果文件）
 * 打成一个可再次导入的 ZIP；导入把 ZIP 交给后端重建项目，成功后刷新列表并切到新项目。
 * 只接管按钮状态与交互，项目列表/历史加载仍由 CreativeView 自己维护。
 *
 * @param {object} ctx
 * @param {() => string|null} ctx.getProjectId 当前项目 ID
 * @param {() => Promise<void>} ctx.refreshProjects 重新拉项目列表
 * @param {(project: object) => Promise<void>} ctx.onProjectImported 导入成功后的选中/加载回调
 */
export function useCreativeProjectTransfer({ getProjectId, refreshProjects, onProjectImported }) {
  const exporting = ref(false)
  const importing = ref(false)

  async function exportCurrentProject() {
    const projectId = getProjectId()
    if (!projectId) { ElMessage.warning('请先选择项目'); return }
    if (exporting.value) return
    exporting.value = true
    try {
      const { blob, filename } = await exportProject(projectId)
      downloadBlob(blob, filename)
      ElMessage.success('已导出项目包')
    } catch (e) {
      console.error('导出项目包失败', e)
      ElMessage.error('导出失败：' + (extractMessage(e) || '未知错误'))
    } finally {
      exporting.value = false
    }
  }

  async function importProjectFile(file) {
    if (!file || importing.value) return
    if (!/\.zip$/i.test(file.name || '')) {
      ElMessage.warning('请选择项目导出的 .zip 文件')
      return
    }
    importing.value = true
    try {
      const project = await importProject(file)
      await refreshProjects()
      if (project?.id) await onProjectImported(project)
      ElMessage.success(`已导入项目「${project?.name || ''}」`)
    } catch (e) {
      console.error('导入项目包失败', e)
      ElMessage.error('导入失败：' + (extractMessage(e) || '未知错误'))
    } finally {
      importing.value = false
    }
  }

  return { exporting, importing, exportCurrentProject, importProjectFile }
}
