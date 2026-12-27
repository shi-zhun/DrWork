import { computed, ref } from 'vue'

/**
 * 空间主页（只读）的开关状态（V4.0 批 3）。
 *
 * <p>主页不绑会话：它的意义就是"不打开某个对话也能看这个目录产出了什么"。
 * 从当前会话打开只是省一步（预填空间 ID），所以 `open-session` 之后要把自己收起来 ——
 * 用户已经到目的地了，主页盖在上面只会挡路。
 *
 * @param {(sessionId: string) => void} switchSession 跳到某个会话（由视图提供）
 * @param {import('vue').Ref<Array>} sessions 会话列表（用来找当前会话绑定的空间）
 * @param {import('vue').Ref<string|null>} currentSessionId 当前会话
 */
export function useSpaceHome(switchSession, sessions, currentSessionId) {
  /** 主页是否展开 */
  const spaceHomeVisible = ref(false)

  /** 当前会话所在的容器空间（Worktree 会话归到父空间）：侧栏分组/空间主页用 */
  const currentWorkspaceId = computed(() => {
    const s = sessions.value.find((x) => x.id === currentSessionId.value)
    return s?.worktree?.parentWorkspaceId || s?.workspaceId || ''
  })

  /**
   * 当前会话的有效工作目录（V4.2）：Worktree 会话是内部空间 ID（worktree 根），
   * 文件侧栏/产物导出/输入区面板必须用它；普通会话与 currentWorkspaceId 相同。
   */
  const currentEffectiveWorkspaceId = computed(
    () => sessions.value.find((x) => x.id === currentSessionId.value)?.workspaceId || ''
  )

  function openSpaceHome() {
    spaceHomeVisible.value = true
  }

  function onOpenSessionFromHome(sessionId) {
    spaceHomeVisible.value = false
    if (sessionId && sessionId !== currentSessionId.value) switchSession(sessionId)
  }

  return {
    spaceHomeVisible, currentWorkspaceId, currentEffectiveWorkspaceId,
    openSpaceHome, onOpenSessionFromHome
  }
}
