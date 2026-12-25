import { extractMessage } from '@/api/http'

/**
 * 读整文件接口的错误分类（产物面板与整文件侧栏共用）。
 *
 * <p>后端业务异常是 HTTP 200 + body.code，所以按 code 判而不是 HTTP 状态：
 * 413 过大、404 不存在（越权也走 404，不泄露存在性）、401/403 登录或权限。
 * 返回的 kind 决定要不要给「重试」按钮 —— 过大与不存在重试一百次也是同一个结果。
 */
export function classifyReadError(e) {
  const code = e?.code
  const msg = e?.message || ''
  if (code === 413 || msg.includes('过大')) {
    return { kind: 'tooLarge', text: '文件超过预览上限（默认 2MB），可用「新窗口打开」查看。' }
  }
  if (code === 404 || msg.includes('不存在')) {
    return { kind: 'notFound', text: '文件不存在或已被移走（可能刚被删除、重命名）。' }
  }
  if (code === 401 || code === 403) {
    return { kind: 'denied', text: '登录状态已失效或没有访问权限，重新登录后再试。' }
  }
  return { kind: 'failed', text: extractMessage(e) || '读取文件失败' }
}
