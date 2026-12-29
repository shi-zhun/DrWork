/**
 * 种子脚本：多 Agent 并行（子智能体并行执行与前端展示）验收数据。
 *
 * 运行：
 *   node tests/seeds/subagent-parallel.mjs
 *
 * 幂等：先清 `demo-` 前缀的演示工作区/会话，再重建 `demo-多agent并行` 工作区与 3 个演示文件。
 * 数据保留在库里供在页面上直接复核；不写数据库，业务对象全部通过真实 HTTP 接口创建。
 */
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { createSeedKit } from '../lib/seed-kit.mjs';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..');
const PREFIX = 'demo-';
const WS_NAME = `${PREFIX}多agent并行`;
const SESSION_TITLE = `${PREFIX}多agent并行`;
const WS_DIR = path.join(ROOT, 'output', 'playwright', 'subagent-parallel', 'demo-workspace');

const FILES = {
  'demo-A.txt': 'demo-A 初始内容：待修改\n第二行保持不变\n',
  'demo-B.txt': 'demo-B 初始内容：待修改\n第二行保持不变\n',
  'demo-C.txt': 'demo-C 初始内容：不参与本轮修改\n',
};

async function main() {
  const kit = createSeedKit();
  await kit.login();

  // 清上一轮 demo 会话/对象；工作区按名称清；绑定在 demo 工作区下的会话即使被自动改过标题也要一起清
  const removed = await kit.purgeDemo();
  const allWs = kit.must(await kit.call('GET', '/api/workspaces'), '读取工作区列表') ?? [];
  const allSessions = kit.must(await kit.call('GET', '/api/sessions'), '读取会话列表') ?? [];
  let removedWs = 0;
  let removedBoundSessions = 0;
  for (const w of allWs.filter((x) => kit.isDemo(x.name))) {
    for (const s of allSessions.filter((x) => x.workspaceId === w.id)) {
      await kit.call('DELETE', `/api/sessions/${s.id}`);
      removedBoundSessions++;
    }
    await kit.call('DELETE', `/api/workspaces/${w.id}`);
    removedWs++;
  }
  console.log(`[seed] 清理上一轮 ${PREFIX} 数据：会话/对象 ${removed} 条，工作区 ${removedWs} 个，工作区下会话 ${removedBoundSessions} 条`);

  // 准备演示工作区目录与文件（磁盘夹具，工作区本身与演示文件内容通过真实工具/接口读取）
  // 先清空目录，避免上轮子任务生成的旧文件残留在文件树里干扰验收
  fs.rmSync(WS_DIR, { recursive: true, force: true });
  fs.mkdirSync(WS_DIR, { recursive: true });
  for (const [name, content] of Object.entries(FILES)) {
    fs.writeFileSync(path.join(WS_DIR, name), content, 'utf8');
  }

  const models = kit.must(await kit.call('GET', '/api/models'), '读取模型列表') ?? [];
  const chat = models.find((m) => m.type === 'CHAT' && m.isDefault)
    ?? models.find((m) => m.type === 'CHAT')
    ?? null;
  if (!chat) throw new Error('没有可用的对话模型（/api/models 无 CHAT 模型）');
  const modelKey = chat.key ?? chat.name;

  const ws = kit.must(await kit.call('POST', '/api/workspaces', {
    body: { name: WS_NAME, rootPath: WS_DIR, accessLevel: 'WRITE' },
  }), '创建演示工作区');

  const session = kit.must(await kit.call('POST', '/api/sessions', {
    body: { title: SESSION_TITLE, model: modelKey, mode: 'agent', workspaceId: ws.id },
  }), '创建演示工作会话');

  console.log('');
  console.log('===== 演示数据已就绪（保留在库中，可直接在平台上查看）=====');
  console.log(`工作区 : ${WS_NAME} (id=${ws.id}, ${ws.rootPath ?? WS_DIR}, 档位 WRITE)`);
  console.log(`文件   : ${Object.keys(FILES).join('、')}`);
  console.log(`会话   : ${SESSION_TITLE} (id=${session.id}, 工作会话 mode=agent, 已绑定工作区, 模型 ${modelKey})`);
  console.log('');
  console.log('页面入口（http://localhost:5173）：');
  console.log('  左侧「空间」→ 找到「demo-多agent并行」→ 打开会话「demo-多agent并行」');
  console.log('  发送可拆分的任务，例如：并行把 demo-A.txt 与 demo-B.txt 的内容分别改成 hello-A / hello-B，完成后汇总。');
  console.log('');
  console.log('注意：运行时需开启子智能体与并行配置：AGENT_SUBAGENT_ENABLED=true、AGENT_SUBAGENT_MAX_PARALLEL>1。');
}

main().catch((e) => {
  console.error(`[seed] 失败: ${e.message}`);
  process.exit(1);
});
