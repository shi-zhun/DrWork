---
name: "ui-ux-pro-max"
description: "UI/UX design intelligence for web, mobile, and desktop. This skill should be used when designing, building, reviewing, or fixing interfaces, including pages, components, design systems, accessibility, interaction, responsive layout, typography, color, charts, and stack-specific UI implementation. Searchable local data: 80 searchable styles (51 active), 194 product palettes and reasoning profiles, 74 font pairings, 141 UX guidelines, 105 icons, 20 GSAP presets, 25 chart types, and 23 stacks."
---

<!-- 自动生成，请勿手改。由 `node tools/sync-skills.mjs` 从 dev-skills/ 重新生成 -->

# ui-ux-pro-max

UI/UX 设计情报技能（nextlevelbuilder/ui-ux-pro-max 上游整包，MIT）：用本地数据库（80 种风格 / 194 套配色与产品画像 / 74 组字体配对 / 141 条 UX 指南 / 23 个技术栈）做设计选型与走查，用 `scripts/search.py`（纯标准库 Python 3）按 `--domain` / `--stack` 检索。
本项目先读同目录 PROJECT.md 换算：只用 `--stack vue` 口径，产出必须映射到 `--dcdr-*` 双主题令牌（禁硬编码 hex、禁引网络字体、动效走既有 uiFx 体系），并以 docs/03-设计与实现/08-前端视觉风格.md 为最高口径。
分工：本技能管设计决策与生成（新页面/组件方案阶段），事后评审用 web-design-guidelines；新设计落码前先给令牌映射表并等确认。

**完整规范**：`dev-skills/vendor/ui-ux-pro-max/SKILL.md` —— 先 Read 再执行，不要只凭上面这段摘要猜测流程。

**本项目适配层**：`dev-skills/vendor/ui-ux-pro-max/PROJECT.md` —— 上游口径与本项目的差异、已由工具强制的护栏。执行前必须一起读，否则会按上游的 React 口径产出错误结论。
