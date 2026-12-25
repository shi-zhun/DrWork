import { ref, watch } from 'vue'
import { ElMessage } from 'element-plus'

/**
 * 右侧整文件侧栏的状态（ChatView 里只保留一行解构，避免把已经超限的视图继续撑大）。
 *
 * <p>只保存"看哪个文件的哪一行"；读文件、停靠、Esc、与产物面板互斥都在
 * {@link WorkspaceFileSidebar} 内部。切会话时侧栏自动收起，避免把上一个会话的文件留在屏幕上。
 *
 * @param {import('vue').ComputedRef<boolean>} isAgent 当前是否为空间模式
 * @param {import('vue').ComputedRef<string>} currentWorkspaceId 当前会话绑定的空间 id
 * @param {import('vue').Ref<string|null>} currentSessionId 当前会话 id
 */
export function useFileSidebar(isAgent, currentWorkspaceId, currentSessionId) {
  const visible = ref(false)
  const path = ref('')
  const line = ref(0)

  function onOpenFile(target) {
    if (!isAgent.value) return
    const nextPath = typeof target === 'string' ? target : target?.path
    if (!nextPath) return
    if (!currentWorkspaceId.value) {
      ElMessage.warning('当前会话还没有绑定空间，无法查看文件')
      return
    }
    path.value = nextPath
    line.value = Number(typeof target === 'object' ? target?.line : 0) || 0
    visible.value = true
  }

  function close() {
    visible.value = false
  }

  /** 只打开文件侧栏（带目录树）；不带具体文件，已有页签保留，没有页签时展示空态 */
  function onOpenFiles() {
    if (!isAgent.value) return
    if (!currentWorkspaceId.value) {
      ElMessage.warning('当前会话还没有绑定空间，无法查看文件')
      return
    }
    path.value = ''
    line.value = 0
    visible.value = true
  }

  watch(currentSessionId, close)

  return { fileVisible: visible, filePath: path, fileLine: line, onOpenFile, onOpenFiles }
}
