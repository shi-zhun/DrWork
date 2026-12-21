import { api, unwrap, asBlobFile } from './http'

// ===== 图片生成项目 =====
export const getProjects = () => unwrap(api.get('/api/projects'))
export const createProject = (data) => unwrap(api.post('/api/projects', data))
export const deleteProject = (id) => api.delete(`/api/projects/${id}`).then(r => r.data)
export const renameProject = (id, name) => api.put(`/api/projects/${id}`, { name }).then(r => r.data)

// ===== 项目包导出 / 导入 =====
// 导出整个项目（生成记录 + 提示词/参数 + 参考图 + 结果文件），可直接再导入还原
export const exportProject = (projectId) =>
  api.get(`/api/projects/${projectId}/export`, { responseType: 'blob' })
    .then((r) => asBlobFile(r, 'project.zip'))

// 导入项目包：multipart 上传，后端新建项目并还原全部记录与文件
export const importProject = (file) => {
  const fd = new FormData()
  fd.append('file', file)
  return unwrap(api.post('/api/projects/import', fd, {
    headers: { 'Content-Type': 'multipart/form-data' }
  }))
}

// ===== 生成任务 =====
export const generateImage = (data) => unwrap(api.post('/api/images/generate', data))
export const getGeneration = (id) => unwrap(api.get(`/api/generations/${id}`))
// 获取项目下的生成记录, 支持按 type 过滤 + 后端分页
// @param {object} opts { type?: 'image'|'video', page?: number, size?: number }
export const getGenerations = (projectId, opts = {}) => {
  const params = {}
  if (opts.type) params.type = opts.type
  if (opts.page) params.page = opts.page
  if (opts.size) params.size = opts.size
  return unwrap(api.get(`/api/projects/${projectId}/generations`, { params }))
}
