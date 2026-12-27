import { defineConfig } from 'vite';
import { join, resolve } from 'node:path';
import { syncProjectData } from './scripts/sync-content.mjs';

const REPO_ROOT = resolve(__dirname, '..');

// 配置加载时先同步一次：保证 public/ 资源（如 dcdr-favicon.svg）在 Vite
// 拷贝 publicDir 之前就位（fresh clone 的首次构建也不会丢文件）
syncProjectData();

// 演示站的「动态」核心：三件事
// 1) buildStart 时先把主仓库状态同步成 generated/project-data.json + public/shots/，再打包；
// 2) dev 时监听主仓库的关键目录（后端源码 / 前端页面 / 发布说明 / 截图 / pom.xml），
//    任一变动 → 重新同步 + 指令浏览器整页刷新；
// 3) 演示站自身的 index.html / src/* 改动走 Vite 原生 HMR，无需重启。
function isWatchedSource(file) {
  const p = file.replace(/\\/g, '/');
  return (
    p.includes('/src/main/java/') ||
    p.includes('/frontend/src/views/') ||
    p.includes('/docs/release/') ||
    p.includes('/docs/images/') ||
    p.endsWith('/pom.xml') ||
    p === `${REPO_ROOT.replace(/\\/g, '/')}/README.md`
  );
}

const syncPlugin = {
  name: 'sync-project-data',
  buildStart() {
    syncProjectData();
  },
  configureServer(server) {
    syncProjectData();
    const watchDirs = [
      join(REPO_ROOT, 'src', 'main', 'java'),
      join(REPO_ROOT, 'frontend', 'src', 'views'),
      join(REPO_ROOT, 'docs', 'release'),
      join(REPO_ROOT, 'docs', 'images'),
      join(REPO_ROOT, 'pom.xml'),
      join(REPO_ROOT, 'README.md'),
    ];
    server.watcher.add(watchDirs);

    let timer = null;
    const onChange = (file) => {
      if (!isWatchedSource(file)) return;
      clearTimeout(timer);
      timer = setTimeout(() => {
        try {
          syncProjectData();
          server.ws.send({ type: 'full-reload', path: '*' });
          server.config.logger.info('[demo-site] 主仓库代码已变动，展示数据已同步并刷新', { timestamp: true });
        } catch (err) {
          server.config.logger.error(`[demo-site] 同步失败：${err.message}`, { timestamp: true });
        }
      }, 250);
    };
    server.watcher.on('change', onChange);
    server.watcher.on('add', onChange);
    server.watcher.on('unlink', onChange);
  },
};

export default defineConfig({
  // 相对路径：产物可以丢到任意静态托管的子目录，不用改配置
  base: './',
  plugins: [syncPlugin],
  server: { port: 5174 },
  preview: {
    host: '0.0.0.0',
    port: 4173,
    // 通过 frp 暴露时 Host 头是公网 IP/域名，Vite 默认只放行 localhost，这里放开静态预览
    allowedHosts: true,
  },
});
