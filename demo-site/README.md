# 静态演示站（demo-site）

个人开源作品 DrWork 的项目导览页：架构分层、执行链路、攻坚记录、质量工程、真实运行截图与复现命令。
纯静态产物，可部署到任意静态托管；数据与截图**不是手写的**——构建时从主仓库自动扫描生成，
改主仓库代码即可更新（本地预览时可验证同步）。

## 快速开始

```bash
cd demo-site
npm install
npm run dev        # 本地预览（http://localhost:5174），改动自动热更新
npm run build      # 生成 dist/，即静态产物
npm run preview    # 本地预览构建产物
```

前置：Node 18+（本机实测 Node 26）。除 Vite 外零依赖。

## 「动态变化」是怎么实现的

| 你改什么 | 效果 |
|---|---|
| `demo-site/index.html` / `src/*` | Vite HMR，浏览器局部即时刷新 |
| 后端 `src/main/java/**`、前端 `frontend/src/views/**`、`pom.xml` | 插件重新扫描：类/控制器/页面数、版本号随之变化，整页刷新 |
| `docs/release/RELEASE-*.md` | 「最新发布」标题与日期自动更新 |
| `docs/images/*.png|jpg|webp` | 图片拷入 `public/shots/`，截图墙自动出现/消失（删图也会同步消失） |
| `docs/**`（Markdown 数变化时） | 文档计数更新 |

实现在两处：

- [`scripts/sync-content.mjs`](scripts/sync-content.mjs) —— 扫描仓库，写出
  `src/generated/project-data.json` 并同步截图到 `public/shots/`。
  可单独执行 `npm run sync` 查看同步摘要。
- [`vite.config.js`](vite.config.js) 的 `sync-project-data` 插件 ——
  `buildStart` 时同步一次；dev 时监听上述主仓库目录，变动后去抖 250ms
  重新同步并下发整页刷新。

`src/generated/` 与 `public/shots/` 都是生成物，已在 `.gitignore` 中，不要手工编辑。

## 部署到任意静态托管

`npm run build` 后把 `dist/` 整个目录交给任意托管即可（GitHub Pages、对象存储、
Nginx 静态目录、Cloudflare Pages 等均可）：

- `vite.config.js` 中 `base: './'` 使用相对路径，产物放在子目录下也能正常打开；
- 站点只有一个页面，无服务端依赖、无接口调用，离线可开；
- 图片在构建时已拷入 `dist/shots/`，无需再引用仓库路径。

如需放到根域名之外的子路径且希望资源路径更干净，也可把 `base` 改为该子路径后重新构建。

## 内容维护

页面文案在 `index.html`（单页结构），样式入口在 `src/style.css`（按关注点拆分到
`src/styles/`，色板取自主项目 `frontend/src/styles/theme.css` 的双主题令牌），
动态绑定逻辑在 `src/main.js`（`ui.js` / `hero.js` / `shots.js` 分模块）。
新增卡片直接在对应区块（如 `#stories`、`#quality`）加一张 `.card` 即可；
截图的图注、分类与叙事顺序在 `scripts/sync-content.mjs` 的 `SHOT_META` 中维护。

注意：本页是个人开源作品的对外展示，内容必须与仓库实况一致。不要把密钥、内部评审结论、
未发布规划细节写进来；版本号、统计数字、截图一律走自动同步，不要手写死数字；
新增技术断言（类名、测试条数、指标）先回仓库核实出处再落笔。
