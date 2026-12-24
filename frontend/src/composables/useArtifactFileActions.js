import { ElMessage } from 'element-plus'
import { downloadWorkspaceFile, getWorkspacePreview, revealWorkspacePath } from '@/api/workspaces'
import { kindOf, mimeOf } from '@/utils/artifact'
import { downloadBlob } from '@/utils/zip'
import { extractMessage } from '@/api/http'

/**
 * 产物文件级动作：新窗口打开、打开所在文件夹。
 * <p>窗口必须在点击的同步栈里先开好，否则 await 回来再 window.open 会被浏览器拦截。
 * <p>按 MIME 分三路，不能一律把 blob URL 交给窗口：
 * <ul>
 *   <li>HTML —— 走带短时令牌的预览 URL（相对路径 JS/CSS/图片可加载），新窗口里仍套 sandbox iframe；</li>
 *   <li>SVG —— 同源 blob 里的脚本能读本站 token，改写一个 sandbox iframe 的查看器；</li>
 *   <li>图片 / PDF / 文本 —— 有可渲染的 MIME，blob URL 直接导航；</li>
 *   <li>其余（Office / 压缩包 / 音视频）—— 没有渲染器，octet-stream 导航只会变成下载
 *       并留下一个白页标签页，所以关掉预开窗口、直接走下载。</li>
 * </ul>
 */
export function useArtifactFileActions(resolveTarget) {
  async function openInNewWindow() {
    const target = resolveTarget()
    if (!target) return
    const win = window.open('', '_blank')
    if (!win) {
      ElMessage.warning('浏览器拦截了新窗口，请允许本站弹出窗口')
      return
    }
    win.opener = null
    try {
      // HTML 依赖同批 JS/CSS/图片，走带短时令牌的预览 URL；新窗口里仍套一层 sandbox iframe，
      // 否则同源页面里的脚本能读本站 localStorage 的登录 Token
      if (kindOf(target.path) === 'html') {
        const link = await getWorkspacePreview(target.workspaceId, target.path)
        writeUrlViewer(win, target.item.name, link?.url || '')
        return
      }
      const { blob, filename } = await downloadWorkspaceFile(target.workspaceId, target.path)
      const type = mimeOf(target.path)
      if (type === 'image/svg+xml') {
        writeHtmlViewer(win, target.item.name, await blob.text())
        return
      }
      if (!type) {
        win.close()
        downloadBlob(blob, filename || target.item.name)
        return
      }
      const url = URL.createObjectURL(new Blob([blob], { type }))
      win.location.href = url
      setTimeout(() => URL.revokeObjectURL(url), 60_000)
    } catch (e) {
      win.close()
      ElMessage.error(extractMessage(e) || '打开失败')
    }
  }

  async function revealInFolder() {
    const target = resolveTarget()
    if (!target) return
    try {
      await revealWorkspacePath(target.workspaceId, target.path)
    } catch (e) {
      ElMessage.error(extractMessage(e) || '打开文件夹失败')
    }
  }

  return { openInNewWindow, revealInFolder }
}

/**
 * HTML 与 SVG 共用：SVG 源码丢进 srcdoc 会被 HTML 解析器当 `<svg>` 元素渲染，
 * 但脚本照样受 sandbox 约束（opaque origin，读不到本站存储）。
 */
export function writeHtmlViewer(win, title, html) {
  writeFrame(win, title, (frame) => { frame.srcdoc = html })
}

/** 新窗口里套一层 sandbox iframe，src 指向后端预览 URL（HTML 的相对路径资源可正常加载） */
export function writeUrlViewer(win, title, url) {
  writeFrame(win, title, (frame) => { frame.src = url })
}

function writeFrame(win, title, configure) {
  win.document.write('<!doctype html><meta charset="utf-8">'
    + '<style>html,body{margin:0;height:100%;background:#0f1422}iframe{display:block;width:100%;height:100%;border:0;background:#fff}</style>'
    + '<iframe sandbox="allow-scripts allow-forms allow-popups" referrerpolicy="no-referrer"></iframe>')
  win.document.title = title || '产物预览'
  win.document.close()
  const frame = win.document.querySelector('iframe')
  if (frame) configure(frame)
}
