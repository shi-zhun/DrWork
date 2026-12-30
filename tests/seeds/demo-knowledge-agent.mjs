/**
 * 示例种子脚本：演示知识库 + 演示专家 + 挂载知识库的对话会话。
 *
 * 运行：
 *   TEST_USER=admin TEST_PASS=<密码> node tests/seeds/demo-knowledge-agent.mjs
 *
 * 幂等：只清理并重建 `demo-` 前缀的数据，其余业务数据不动。
 * 数据保留在库里供用户在平台上直接点开查看。
 */
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { createSeedKit } from '../lib/seed-kit.mjs';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..');
const FIXTURE = path.join(ROOT, 'tests', 'fixtures', 'knowledge-sample.md');

const PREFIX = 'demo-';

async function main() {
  const kit = createSeedKit();
  await kit.login();

  const removed = await kit.purgeDemo();
  console.log(`[seed] 清理上一轮 ${PREFIX} 数据 ${removed} 条`);

  // 取当前部署的默认对话模型（避免硬编码一个本部署不存在的模型）
  const models = kit.must(await kit.call('GET', '/api/models'), '读取模型列表') ?? [];
  const chatModel = models.find((m) => m.type === 'CHAT' && m.isDefault)?.name
    ?? models.find((m) => m.type === 'CHAT')?.name ?? 'qwen-plus';

  // 1) 知识库 + 上传样例文档（异步入库，轮询到终态再报告）
  const kb = kit.must(await kit.call('POST', '/api/knowledge-bases', {
    body: {
      name: `${PREFIX}产品知识库`,
      description: 'AI 自体验演示数据（可重复生成）',
      visibility: 'USER',
    },
  }), '创建知识库');
  const kbId = kb.id;

  const upload = await kit.uploadDocument(kbId, FIXTURE);
  kit.must(upload, '上传知识库文档');

  let docs = [];
  let docStatus = 'unknown';
  try {
    docs = await kit.waitFor(async () => {
      const r = await kit.call('GET', `/api/knowledge-bases/${kbId}/documents`);
      const list = kit.ok(r) ? (kit.data(r) ?? []) : [];
      docStatus = list[0]?.status ?? 'unknown';
      // 终态只有 completed / failed；pending / indexing 都还在处理中
      return docStatus === 'completed' || docStatus === 'failed' ? list : null;
    }, { timeoutMs: 30000, label: '等待文档入库终态' });
  } catch (e) {
    console.warn(`[seed] 文档仍在入库或入库超时：${e.message}（检索可能暂不可用）`);
  }
  if (docStatus === 'failed') {
    console.warn('[seed] 文档入库失败（多半是 Embedding 模型 Key 未配置），知识库可见但无法检索');
  }

  // 2) 演示专家
  const agent = kit.must(await kit.call('POST', '/api/agents', {
    body: {
      name: `${PREFIX}API 评审专家`,
      description: 'AI 自体验演示数据，用于验证专家列表与对话入口',
      persona: '你是资深 API 架构师，评审时先列风险再给改法。',
      model: chatModel,
      tools: [],
      temperature: 0.3,
    },
  }), '创建演示专家');
  const agentId = agent.id;

  // 3) 对话会话并挂载知识库
  const session = kit.must(await kit.call('POST', '/api/sessions', {
    body: { title: `${PREFIX}知识库问答`, model: chatModel, mode: 'chat' },
  }), '创建演示会话');
  const sessionId = session.id;

  kit.must(await kit.call('PUT', `/api/sessions/${sessionId}/knowledge-bases`, {
    body: { knowledgeBaseIds: [kbId] },
  }), '会话挂载知识库');

  console.log('');
  console.log('===== 演示数据已就绪（保留在库中，可直接在平台上查看）=====');
  console.log(`知识库 : ${PREFIX}产品知识库  (id=${kbId}, 文档 ${docs.length} 篇, 状态 ${docStatus})`);
  console.log(`专家   : ${PREFIX}API 评审专家 (id=${agentId}, 模型 ${chatModel})`);
  console.log(`会话   : ${PREFIX}知识库问答 (id=${sessionId}, 已挂载知识库)`);
  console.log('');
  console.log('页面入口（http://localhost:5173）：');
  console.log('  1. 左侧「知识库」→ 找到「demo-产品知识库」→ 文档列表应有 knowledge-sample.md');
  console.log('  2. 左侧「专家」→ 专家列表应有「demo-API 评审专家」');
  console.log('  3. 左侧「对话」→ 会话列表选「demo-知识库问答」→ 提问应引用样例文档内容');
}

main().catch((e) => {
  console.error(`[seed] 失败: ${e.message}`);
  process.exit(1);
});
