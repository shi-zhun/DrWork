import { api, unwrap, asBlobFile } from './http'
import { normalizeSkillRow } from '../utils/skillItem.js'

// ===== V4.1 技能管理 (/api/skills) =====
// 技能 = 磁盘上的 SKILL.md 目录包（可带 references/assets/scripts）；脚本只在隔离容器执行。

// 技能目录完整响应: { items: 归一化数组, errors: SkillError{source,path,message}[] }，供管理页提示解析失败文件
export const listSkills = async (forceReload = false) => {
  const res = await unwrap(api.get('/api/skills', { params: { forceReload } }))
  const items = (Array.isArray(res) ? res : (res?.items || [])).map(normalizeSkillRow)
  return { items, errors: Array.isArray(res?.errors) ? res.errors : [] }
}

// 技能数组(对话页/专家页按列表消费; 兼容后端 SkillItem 的 disabled → enabled)
export const getSkills = async (forceReload = false) => (await listSkills(forceReload)).items

// 技能详情(含指令正文与参考资源内容); 文件口径下 name 即标识
export const getSkill = (name) => unwrap(api.get(`/api/skills/${encodeURIComponent(name)}`))

// 创建技能(正文与资源有大小上限, 仅支持文本; 标识须 kebab-case)
export const createSkill = (payload) => unwrap(api.post('/api/skills', payload))

// 更新技能: resources 省略(null)时后端保留磁盘旧资源; 保存成功自动清除骨架待补全标记
export const updateSkill = (name, payload) =>
  unwrap(api.put(`/api/skills/${encodeURIComponent(name)}`, payload))

export const deleteSkill = (id) => unwrap(api.delete(`/api/skills/${id}`))

// 启用/停用(停用后不再进入模型可见的技能目录)
export const setSkillEnabled = (id, enabled) =>
  unwrap(api.post(`/api/skills/${id}/enabled`, null, { params: { enabled } }))

// 导入整包技能(上传 .zip; 同名默认拒绝, overwrite=true 才覆盖)
export const importSkillPackage = (file, overwrite = false) => {
  const fd = new FormData()
  fd.append('file', file)
  return unwrap(api.post('/api/skills/import', fd, {
    params: { overwrite },
    headers: { 'Content-Type': 'multipart/form-data' }
  }))
}

// 导出整包技能(zip: SKILL.md + references/assets/scripts + 附属文件)
export const exportSkillPackage = (id) =>
  api.get(`/api/skills/${id}/export`, { responseType: 'blob' })
    .then((r) => asBlobFile(r, `${id}.zip`))

// ===== V3.1 技能市场 (/api/skill-market) =====
// 外部依赖(SkillHub), 默认关闭。status 不受开关限制, 用于区分"未启用"与"上游异常"。

export const getSkillMarketStatus = () => unwrap(api.get('/api/skill-market/status'))

export const getSkillMarketCategories = () => unwrap(api.get('/api/skill-market/categories'))

// 可选排序方式(后端静态枚举, 不依赖上游; 由后端下发避免两边标签漂移)
export const getSkillMarketSorts = () => unwrap(api.get('/api/skill-market/sorts'))

// 市场列表 (params: { page, pageSize, keyword, category }); page 从 0 开始
export const getSkillMarketSkills = (params = {}) =>
  unwrap(api.get('/api/skill-market/skills', { params: { page: 0, pageSize: 12, ...params } }))

export const searchSkillMarket = (q, limit = 20) =>
  unwrap(api.get('/api/skill-market/search', { params: { q, limit } }))

export const getSkillMarketDetail = (slug, namespace) =>
  unwrap(api.get(`/api/skill-market/skills/${encodeURIComponent(slug)}`, {
    params: namespace ? { namespace } : {}
  }))

// 引入市场技能: 产出"元数据骨架 + 待补全正文", 且以停用状态入库
export const installSkillFromMarket = (data) => unwrap(api.post('/api/skill-market/install', data))
