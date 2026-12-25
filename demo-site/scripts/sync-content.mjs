// 把主仓库的真实状态扫描成演示站的展示数据，并把产品截图拷到 public/shots/。
// 数据源：pom.xml（版本号）、src/main/java（类/控制器数）、frontend/src/views（页面数）、
//         docs/release（最新发布）、docs/images（截图）、docs/**（文档数）。
// 在哪儿运行都行：以仓库根（本文件上两级）为锚点，不依赖当前工作目录。
import { readdirSync, readFileSync, writeFileSync, mkdirSync, copyFileSync, rmSync, existsSync } from 'node:fs';
import { join, dirname, resolve, extname } from 'node:path';
import { fileURLToPath } from 'node:url';

const DEMO_ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const REPO_ROOT = resolve(DEMO_ROOT, '..');

// 截图文件名（去扩展名）→ 对外展示 caption（取自 README「产品截图」一节的真实图注）；
// 未列出的文件回退到前两位编号
const SHOT_CAPTIONS = {
  '02-chat': '对话工作台（知识库检索引用）',
  '03-creative': '创作模式（图片生成）',
  '03-creative-2': '创作模式（视频生成）',
  '04-knowledge': '知识库与检索测试',
  '05-expert': '专家工作台（我的专家）',
  '05-expert-skills': '专家工作台（技能）',
  '06-memory': '长期记忆',
  '07-auto': '自动化（工作流 / DAG 编排 / 定时任务）',
  '08-ops': '运维监控与成本',
  '09-admin': '管理后台（系统概览 / 用户 / 审计）',
  '11-theme': '空间模式（深色主题与文件侧栏）',
  '11-workspace': '空间模式（对话与产物）',
  '11-workspace-product': '空间模式（HTML 产物预览）',
  '11-workspace-tokens': '空间模式（Token 消耗明细）',
};

function walk(dir, ext) {
  if (!existsSync(dir)) return [];
  const out = [];
  for (const ent of readdirSync(dir, { withFileTypes: true })) {
    const p = join(dir, ent.name);
    if (ent.isDirectory()) out.push(...walk(p, ext));
    else if (!ext || extname(ent.name) === ext) out.push(p);
  }
  return out;
}

function readVersion() {
  const pom = readFileSync(join(REPO_ROOT, 'pom.xml'), 'utf8');
  const m = pom.match(/<artifactId>(?:drwork-agent|dcdr-agent)<\/artifactId>[\s\S]{0,200}?<version>([^<]+)<\/version>/);
  return m ? m[1].trim() : 'unknown';
}

function readLatestRelease() {
  const dir = join(REPO_ROOT, 'docs', 'release');
  const files = readdirSync(dir).filter((f) => /^RELEASE-v[\d.]+\.md$/.test(f)).sort().reverse();
  if (!files.length) return { title: '', date: '', file: '' };
  const file = files[0];
  const text = readFileSync(join(dir, file), 'utf8');
  const title = (text.match(/^#\s+(.+)$/m) || [])[1] || file;
  const date = (text.match(/发布日期[:：]\s*([\d-]+)/) || [])[1] || '';
  return { title: title.trim(), date, file };
}

export function syncProjectData() {
  const javaFiles = walk(join(REPO_ROOT, 'src', 'main', 'java'), '.java');
  let controllers = 0;
  for (const f of javaFiles) {
    if (readFileSync(f, 'utf8').includes('@RestController')) controllers += 1;
  }

  const views = walk(join(REPO_ROOT, 'frontend', 'src', 'views'), '.vue');
  const docs = walk(join(REPO_ROOT, 'docs'), '.md');

  // Logo / favicon：使用产品正式图标（frontend/public/dcdr-favicon.svg），
  // 每次同步都覆盖拷贝，主项目更换 Logo 后演示站自动跟随
  const faviconSrc = join(REPO_ROOT, 'frontend', 'public', 'dcdr-favicon.svg');
  if (existsSync(faviconSrc)) {
    mkdirSync(join(DEMO_ROOT, 'public'), { recursive: true });
    copyFileSync(faviconSrc, join(DEMO_ROOT, 'public', 'dcdr-favicon.svg'));
  }

  // 截图：拷进 public/shots/，旧文件先清掉，保证删掉的图不再出现在站上
  const shotsDir = join(DEMO_ROOT, 'public', 'shots');
  rmSync(shotsDir, { recursive: true, force: true });
  mkdirSync(shotsDir, { recursive: true });
  const shotFiles = readdirSync(join(REPO_ROOT, 'docs', 'images'))
    .filter((f) => /\.(png|jpe?g|webp)$/i.test(f))
    .sort();
  const shots = shotFiles.map((file) => {
    copyFileSync(join(REPO_ROOT, 'docs', 'images', file), join(shotsDir, file));
    const base = file.replace(/\.[^.]+$/, '');
    return { file, src: `shots/${file}`, caption: SHOT_CAPTIONS[base] || SHOT_CAPTIONS[base.slice(0, 2)] || base };
  });

  const data = {
    generatedAt: new Date().toISOString(),
    version: readVersion(),
    release: readLatestRelease(),
    stats: {
      javaFiles: javaFiles.length,
      controllers,
      views: views.length,
      docs: docs.length,
      screenshots: shots.length,
    },
    shots,
  };

  const outDir = join(DEMO_ROOT, 'src', 'generated');
  mkdirSync(outDir, { recursive: true });
  writeFileSync(join(outDir, 'project-data.json'), JSON.stringify(data, null, 2) + '\n', 'utf8');
  return data;
}

// 直接 `npm run sync` 时跑一次并打印摘要
if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const d = syncProjectData();
  console.log(`[demo-site] 已同步 v${d.version}｜后端类 ${d.stats.javaFiles}｜控制器 ${d.stats.controllers}｜前端页面 ${d.stats.views}｜文档 ${d.stats.docs}｜截图 ${d.stats.screenshots}`);
}
