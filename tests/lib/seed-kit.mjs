/**
 * 种子脚本公共工具（requirement-delivery 技能的配套基础设施）。
 *
 * 为什么单独抽出来：
 *   - 每次验收都要「把数据造到平台可直接看到的状态」，不能每次临时 curl；
 *   - 种子数据必须走真实 HTTP 接口（不直写数据库，否则绕过业务校验，体验结果不可信）；
 *   - 统一用 `demo-` 前缀 + 先清后建，保证脚本可重复跑、不污染真实业务数据。
 *
 * 用法见 tests/seeds/README.md 与 tests/seeds/demo-knowledge-agent.mjs。
 * 凭据只从环境变量 TEST_USER / TEST_PASS 读取，禁止写进脚本或日志。
 */
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

/** 环境变量没给时回落到仓库根目录 .env（本地配置，只读；值不打印）。 */
function readDotEnv(key) {
  const envPath = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..', '.env');
  if (!fs.existsSync(envPath)) return undefined;
  const line = fs.readFileSync(envPath, 'utf8').split(/\r?\n/)
    .find((l) => l.trim().startsWith(`${key}=`));
  if (!line) return undefined;
  let v = line.slice(line.indexOf('=') + 1).trim();
  if ((v.startsWith('"') && v.endsWith('"')) || (v.startsWith("'") && v.endsWith("'"))) v = v.slice(1, -1);
  return v || undefined;
}

/** 从环境变量（或根目录 .env）读配置；缺账号密码时直接退出（退出码 2），不要用占位凭据继续跑。 */
export function seedConfig({ prefix = 'demo-' } = {}) {
  const argBaseIdx = process.argv.indexOf('--base');
  const rawBase = argBaseIdx >= 0 && process.argv[argBaseIdx + 1]
    ? process.argv[argBaseIdx + 1]
    : (process.env.BASE_URL || 'http://127.0.0.1:8080');
  const base = rawBase.replace(/\/+$/, '');
  const user = process.env.TEST_USER || readDotEnv('TEST_USER');
  const pass = process.env.TEST_PASS || readDotEnv('TEST_PASS');
  if (!user || !pass) {
    console.error('缺少 TEST_USER / TEST_PASS（环境变量或仓库根目录 .env 中配置，不要把密码写进脚本）');
    console.error('示例：node tests/seeds/demo-knowledge-agent.mjs');
    process.exit(2);
  }
  return { base, user, pass, prefix };
}

export function createSeedKit(config = seedConfig()) {
  const { base, user, pass, prefix = 'demo-' } = config;
  let token = null;

  async function call(method, url, { body, headers = {}, form } = {}) {
    const h = { ...headers };
    if (token && !h.Authorization) h.Authorization = `Bearer ${token}`;
    let payload;
    if (form) {
      payload = form;
    } else if (body !== undefined) {
      h['Content-Type'] = 'application/json';
      payload = JSON.stringify(body);
    }
    const started = Date.now();
    const res = await fetch(base + url, { method, headers: h, body: payload });
    const text = await res.text();
    let json = null;
    try { json = text ? JSON.parse(text) : null; } catch { /* 非 JSON 响应保留原文 */ }
    return { status: res.status, ms: Date.now() - started, json, text };
  }

  const ok = (r) => r.status === 200 && r.json?.code === 200;
  const data = (r) => r.json?.data;

  function must(r, label) {
    if (!ok(r)) {
      const msg = r.json?.message ?? (r.text ? r.text.slice(0, 160) : '');
      throw new Error(`${label} 失败: http=${r.status} code=${r.json?.code ?? 'n/a'} ${msg}`);
    }
    return data(r);
  }

  async function login() {
    const r = await call('POST', '/api/auth/login', { body: { username: user, password: pass } });
    const d = must(r, '登录');
    token = d?.accessToken;
    if (!token) throw new Error('登录响应缺少 accessToken');
    return d;
  }

  /** 是否是本脚本/同前缀创建的演示数据（只清这些，绝不动真实业务数据）。 */
  function isDemo(name) {
    return typeof name === 'string' && name.trim().toLowerCase().startsWith(prefix.toLowerCase());
  }

  function rowsOf(r) {
    const d = r.json?.data;
    return Array.isArray(d) ? d : (Array.isArray(d?.content) ? d.content : []);
  }

  async function tidy(listUrl, deleteUrl, pickName) {
    const r = await call('GET', listUrl);
    if (!ok(r)) return 0;
    let n = 0;
    for (const row of rowsOf(r)) {
      if (isDemo(pickName(row))) {
        await call('DELETE', deleteUrl(row));
        n++;
      }
    }
    return n;
  }

  /** 清理所有 `demo-` 前缀的演示对象（会话 / 专家 / 知识库 / 工作流 / 定时任务 / 项目 / 记忆）。 */
  async function purgeDemo() {
    let removed = 0;
    removed += await tidy('/api/sessions', (x) => `/api/sessions/${x.id}`, (x) => x.title);
    removed += await tidy('/api/agents', (x) => `/api/agents/${x.id}`, (x) => x.name);
    removed += await tidy('/api/knowledge-bases', (x) => `/api/knowledge-bases/${x.id}`, (x) => x.name);
    removed += await tidy('/api/workflows', (x) => `/api/workflows/${x.id}`, (x) => x.name);
    removed += await tidy('/api/scheduled-tasks', (x) => `/api/scheduled-tasks/${x.id}`, (x) => x.name);
    removed += await tidy('/api/projects', (x) => `/api/projects/${x.id}`, (x) => x.name);
    const mem = await call('GET', '/api/memories');
    if (ok(mem)) {
      for (const m of data(mem) ?? []) {
        if (isDemo(m.content)) {
          await call('DELETE', `/api/memories/${m.id}`);
          removed++;
        }
      }
    }
    return removed;
  }

  /** 上传一份本地文件到知识库（multipart，真实接口）。 */
  async function uploadDocument(kbId, filePath, mime = 'text/markdown') {
    if (!fs.existsSync(filePath)) throw new Error(`素材文件不存在: ${filePath}`);
    const form = new FormData();
    const buf = fs.readFileSync(filePath);
    form.append('file', new Blob([buf], { type: mime }), path.basename(filePath));
    return call('POST', `/api/knowledge-bases/${kbId}/documents`, { form });
  }

  /** 轮询直到条件成立或超时（例如文档异步入库到终态）。 */
  async function waitFor(fn, { timeoutMs = 20000, intervalMs = 800, label = '等待条件' } = {}) {
    const deadline = Date.now() + timeoutMs;
    let last;
    while (Date.now() < deadline) {
      last = await fn();
      if (last) return last;
      await new Promise((res) => setTimeout(res, intervalMs));
    }
    throw new Error(`${label} 超时（${timeoutMs}ms）`);
  }

  return {
    base, user, prefix,
    call, login, ok, data, must,
    isDemo, tidy, purgeDemo, uploadDocument, waitFor,
    get token() { return token; },
  };
}
