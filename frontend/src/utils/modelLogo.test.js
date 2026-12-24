import test from 'node:test'
import assert from 'node:assert/strict'
import { resolveModelBrand } from './modelLogo.js'

/**
 * 消息 → 厂商图标的判定规则。
 * <p>
 * 后端落库的是模型逻辑主键 key（内置=上游 model id，自定义是 custom:&lt;uuid&gt;），只能靠配置里的
 * provider / model 字段认厂商；清单没加载到、模型被删时还得退化成扫标识本身。
 */

const MODELS = [
  { key: 'deepseek-chat', provider: 'deepseek', model: 'deepseek-v4-flash', label: 'DeepSeek' },
  { key: 'qwen-chat', provider: 'qwen', model: 'qwen3.8-flash', label: '通义千问' },
  { key: 'zhipu-chat', provider: 'zhipu', model: 'glm-4-plus', label: '智谱 GLM' },
  { key: 'openai-chat', provider: 'openai', model: 'gpt-4o', label: 'GPT-4o' },
  { key: 'ollama-chat', provider: 'ollama', model: 'qwen3:8b', label: '本地 Ollama' },
  { key: 'hunyuan-chat', provider: 'hunyuan', model: 'hy4', label: '腾讯混元' },
  { key: 'minimax-chat', provider: 'minimax', model: 'MiniMax-M3.1-Flash', label: 'MiniMax' },
  { key: 'doubao-chat', provider: 'bytedance', model: 'doubao-seed-evolving', label: '豆包' },
  { key: 'ernie-chat', provider: 'qianfan', model: 'ernie-5.1', label: '文心一言' },
  { key: 'kling-video', provider: 'kuaishou', model: 'kling-v1', label: '可灵' },
  { key: 'mimo-chat', provider: 'xiaomi', model: 'MiMo-V2-Flash', label: '小米 MiMo' },
  { key: 'wan-video', provider: 'wan', model: 'wan2.7-t2v-2026-06-12', label: '通义万相' }
]

test('内置模型按 provider 判定', () => {
  assert.equal(resolveModelBrand('deepseek-chat', MODELS), 'deepseek')
  assert.equal(resolveModelBrand('qwen-chat', MODELS), 'qwen')
  assert.equal(resolveModelBrand('zhipu-chat', MODELS), 'zai')
  assert.equal(resolveModelBrand('openai-chat', MODELS), 'openai')
  assert.equal(resolveModelBrand('ollama-chat', MODELS), 'ollama')
})

test('2026-11 补齐的五家: 混元 / MiniMax / 豆包 / 文心 / 可灵', () => {
  assert.equal(resolveModelBrand('hunyuan-chat', MODELS), 'hunyuan')
  assert.equal(resolveModelBrand('minimax-chat', MODELS), 'minimax')
  // provider=bytedance 是火山方舟, 内置清单里跑的是豆包 → 用豆包标
  assert.equal(resolveModelBrand('doubao-chat', MODELS), 'doubao')
  assert.equal(resolveModelBrand('ernie-chat', MODELS), 'wenxin')
  assert.equal(resolveModelBrand('kling-video', MODELS), 'kling')
  // 通义万相没有独立图标, 复用 qwen
  assert.equal(resolveModelBrand('wan-video', MODELS), 'qwen')
})

test('OpenCode 网关标识显示 OpenCode 图标，不按型号回退到上游厂商', () => {
  const models = [
    { key: 'deepseek-v4.1-flash', provider: 'opencode', model: 'deepseek-v4.1-flash', label: 'deepseek-v4.1-flash' },
    { key: 'glm-5.3', provider: 'opencode', model: 'glm-5.3', label: 'glm-5.3' }
  ]
  assert.equal(resolveModelBrand('deepseek-v4.1-flash', models), 'opencode')
  assert.equal(resolveModelBrand('glm-5.3', models), 'opencode')
  // 没有 provider 线索时仍按型号关键词兜底（清单未加载/消息里的旧标识）
  assert.equal(resolveModelBrand('deepseek-v4.1-flash', []), 'deepseek')
})

test('小米 MiMo: provider=xiaomi 与型号关键词都归到 mimo', () => {
  assert.equal(resolveModelBrand('mimo-chat', MODELS), 'mimo')
  // 清单没加载到 / 模型已删时，型号本身也要认得出
  assert.equal(resolveModelBrand('MiMo-V2-Flash', []), 'mimo')
})

test('自定义模型靠真实模型名判定', () => {
  const custom = [
    { key: 'custom:1a2b3c4d', provider: 'openai-compatible', model: 'deepseek-ai/DeepSeek-V3' },
    { key: 'custom:9f8e7d6c', provider: 'openai-compatible', model: 'Qwen/Qwen3-235B' },
    { key: 'custom:aaaa1111', provider: 'openai-compatible', model: 'glm-4.6' },
    { key: 'custom:bbbb2222', provider: 'openai-compatible', model: 'gpt-4o-mini' },
    { key: 'custom:cccc3333', provider: 'openai-compatible', model: 'claude-sonnet-4' },
    { key: 'custom:dddd4444', provider: 'openai-compatible', model: 'kimi-k2' },
    { key: 'custom:11112222', provider: 'openai-compatible', model: 'hy3-x' },
    { key: 'custom:33334444', provider: 'openai-compatible', model: 'MiniMax-M2.7' },
    { key: 'custom:55556666', provider: 'openai-compatible', model: 'doubao-seed-1.8' },
    { key: 'custom:77778888', provider: 'openai-compatible', model: 'ernie-5.1' },
    { key: 'custom:88889999', provider: 'openai-compatible', model: 'MiMo-V2-Flash' }
  ]
  assert.equal(resolveModelBrand('custom:1a2b3c4d', custom), 'deepseek')
  assert.equal(resolveModelBrand('custom:9f8e7d6c', custom), 'qwen')
  assert.equal(resolveModelBrand('custom:aaaa1111', custom), 'zai')
  assert.equal(resolveModelBrand('custom:bbbb2222', custom), 'openai')
  assert.equal(resolveModelBrand('custom:cccc3333', custom), 'anthropic')
  assert.equal(resolveModelBrand('custom:dddd4444', custom), 'moonshot')
  // 混元型号前缀 hy3/hy4 也算线索(自定义模型里常直接写型号)
  assert.equal(resolveModelBrand('custom:11112222', custom), 'hunyuan')
  assert.equal(resolveModelBrand('custom:33334444', custom), 'minimax')
  assert.equal(resolveModelBrand('custom:55556666', custom), 'doubao')
  assert.equal(resolveModelBrand('custom:77778888', custom), 'wenxin')
  assert.equal(resolveModelBrand('custom:88889999', custom), 'mimo')
})

test('openai-compatible 本身不算厂商线索', () => {
  const custom = [{ key: 'custom:eeee5555', provider: 'openai-compatible', model: 'my-finetune-v2' }]
  assert.equal(resolveModelBrand('custom:eeee5555', custom), '')
})

test('清单还没加载 / 模型已删时按标识本身兜底', () => {
  assert.equal(resolveModelBrand('deepseek-chat', []), 'deepseek')
  assert.equal(resolveModelBrand('qwen-max', null), 'qwen')
})

test('认不出 / 空值 → 空字符串（调用方回退平台 logo）', () => {
  assert.equal(resolveModelBrand('', MODELS), '')
  assert.equal(resolveModelBrand(null, MODELS), '')
  assert.equal(resolveModelBrand('workflow:翻译流水线', MODELS), '')
})

test('provider 大小写不敏感', () => {
  assert.equal(resolveModelBrand('x', [{ key: 'x', provider: 'DeepSeek' }]), 'deepseek')
})
