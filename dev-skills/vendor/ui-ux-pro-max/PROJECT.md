# 本项目适配层（Vue 3 + Element Plus + 双主题令牌）

上游 `SKILL.md` 与其数据库是**全球化通用口径**（React / Next.js / Tailwind / shadcn 栈、
网络字体、移动优先），直接照搬会产出与本项目冲突的建议。
执行前：先按上游 SKILL.md 的流程检索拿数据，再按下表换算后落地；与本文件冲突的，
以 `docs/03-设计与实现/08-前端视觉风格.md`（强制规范）和 `frontend/src/styles/theme.css` 令牌为准。

## 一、先读本项目的（上游没有的）

| 文件 | 决定什么 |
|---|---|
| `docs/03-设计与实现/08-前端视觉风格.md` | 色彩/字号/间距/圆角/层级纪律、动效与页签滑块体系、交付验证清单——**高于上游的任何泛化建议** |
| `frontend/src/styles/theme.css` | 唯一设计令牌源：`--dcdr-*`，深/浅两套主题同名成对定义，组件只许用令牌 |
| `dev-skills/coding-manual.md` | 动手前先讲思路等确认、影响面评估；本技能的产出同样遵守，不直接落码 |

## 二、技术栈与口径换算表

| 上游口径 | 本项目等价物 / 处理 |
|---|---|
| `--stack react` / `nextjs` / `html-tailwind` / `shadcn` 规则 | **不用**。检索时只選 `--stack vue`（数据在 `data/stacks/vue.csv`）；其余栈数据仅作风格参考，落地一律 Vue 3 + Element Plus + scoped CSS |
| 原子化类名（Tailwind） | 不生成。本项目是组件类 + scoped 样式，尺寸/间距走 `--dcdr-space-*`、`--dcdr-fs-*` 阶梯 |
| 上游色板（hex / HSL） | 只作选型灵感。落地必须映射到 `--dcdr-accent` / `--dcdr-text-*` / `--dcdr-surface*` 等语义令牌，**并在深、浅两套主题里各给一个值**；组件内禁硬编码 hex（浅色档是中性黑白体系：底 `#fbfbfd`、字 `#1d1d1f`、按钮蓝 `#0071e3`，与上游推荐色冲突时以本项目档为准） |
| Google Fonts 网络字体配对 | **不直接引入**。本项目字体栈是系统栈（`--dcdr-font-sans`/`--dcdr-font-mono`），等宽字体 JetBrains Mono 自托管。新增字体须先评估包体（`frontend/scripts/bundle-budget.json`，`npm run size` 会拦）并改令牌，不在组件里引网络字体 |
| GSAP 动画预设（20 个） | 不新引动画库。动效走既有体系：`--dcdr-ease` / `--dcdr-ease-spring`、`interactions/uiFx.js`（聚光灯/倾斜/磁吸/页签滑块）。过渡只动颜色/投影/透明度/位移，禁 `transition: all`（stylelint 会拦） |
| Phosphor / 105 图标库 | 不按上游清单引图标集。图标一律用项目既有的 `@element-plus/icons-vue`；emoji 禁当图标（上游同口径） |
| 44×44px 最小触摸目标 | 本项目是桌面工作台（非移动 App），密集面板控件以既有 28–34px 高度为口径；判定问题时不拿 44px 当硬线，键盘可达与焦点可见才是硬要求 |
| mobile-first 断点 / 底部导航 | 不照搬。本项目以桌面布局为主，断点沿用所在页面既有惯例；工作区类页面在窄屏下可降级但不重排结构 |
| `--design-system` 生成整套设计系统并落盘 | 可用，但**先确认落盘位置与用户**，且生成物要按第一节的令牌体系改写后再入仓，不能把上游 tokens 原样当本项目设计系统 |

## 三、检索脚本怎么跑（本机 Windows 实测口径）

```powershell
# --domain 与 --stack 不能同时传（上游 CLI 会报错），分两次查
python dev-skills/vendor/ui-ux-pro-max/scripts/search.py "智能助手工作台 深色" --domain style
python dev-skills/vendor/ui-ux-pro-max/scripts/search.py "数据表格" --stack vue
python dev-skills/vendor/ui-ux-pro-max/scripts/search.py "表单自动完成" --domain ux
```

- 前置：Python 3（`python --version` 可用；纯标准库，零安装）。脚本须从技能目录或以
  脚本绝对/相对路径运行（上游 SKILL.md 有说明），数据文件相对 `data/` 目录定位。
- 域（`--domain`）：style / color / typography / ux / product / chart / gsap(勿用，见上表) / icon / landing / app 等，以 `search.py --help` 为准。

## 四、已有护栏（不要重复建议/不要报）

这些已由工具或约定强制，产出方案时直接遵守，不必再当作「建议」列出：

- `transition: all`、裸大 z-index —— stylelint 拦；浮层层级从 `--dcdr-z-*` 取。
- 组件内硬编码色值/裸字号 —— 约定禁令；颜色只进令牌、EP 形状覆盖只进 `styles/element.css`。
- 下拉一律 `el-select`，禁新原生 `<select>`。
- 双主题：任何颜色改动都要在深、浅两套令牌里成对出现，漏一套会在另一套主题下穿帮。

## 五、与 web-design-guidelines 的分工

- **本技能**：设计决策与生成——选风格/配色/排版/布局/动效参数，新页面与新组件的方案阶段用。
- **`web-design-guidelines`**：事后评审——按 Vercel 规范对已写代码挑刺（`file:line` 清单）。
- 一次任务里先本技能定方案（给用户确认后落码），收尾时可用 web-design-guidelines 评审一遍；
  两者的换算都以各自 `PROJECT.md` 为准，结论冲突时以本项目视觉风格文档为最高优先级。

## 六、产出格式要求（本项目额外加）

- 设计建议落码前，先给一张**令牌映射表**：上游建议值 → 本项目 `--dcdr-*` 变量名 →
  深色档取值 / 浅色档取值。没有对应令牌的，建议改令牌而不是在组件里写死值。
- 涉及新字体/新依赖/新动画库的方案，必须同时评估包体积预算（`npm run build` + `npm run size`）。
- 落地后按视觉风格文档的交付验证清单自检：深、浅两套主题各检查一遍；动过前端跑
  `npm run lint && npm run test && npm run build`。
