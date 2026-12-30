# DrWork v4.2.0

基于 Spring Boot + WebFlux + Vue 3 的个人多模态 AI 助手工作台。V4.2 聚焦「在真实项目里长期工作」：分支开发模式与 Worktree 任务隔离、并行子智能体与只读子对话，以及一批工作台体验增强（待我处理收件箱、今日简报、专注模式、强调色预设、技能/工作流沉淀、记忆注入清单、双模型对比、运行时间线、长内容阅读）；同时扩充 OpenCode Go 内置模型，并把检索/联网健康度查询从十几秒降到毫秒级。

> 发布日期: 2026-12-30 ｜ 对应分支: `feature/v4.2.0` ｜ 前序里程碑: [v4.1.0](RELEASE-v4.1.0.md) ｜ 需求基线: [02-需求规格说明书.md](../01-产品与需求/02-需求规格说明书.md)
>
> 本版未单独立规划文档，逐项改动与验收见 [`docs/03-设计与实现/09-创意批次-收件箱与技能沉淀.md`](../03-设计与实现/09-创意批次-收件箱与技能沉淀.md) 以及 `specs/branch-dev-mode/`、`specs/subagent-*`。

## ✨ 核心特性

### 分支开发模式与任务隔离

- **分支选择 / 新建 / 初始化**：空间内可查看当前 Git 分支，切换或新建分支；非 Git 目录可按引导初始化仓库。分支徽标常驻输入区，切换后同步侧栏与当前会话。
- **Worktree 任务隔离**：支持从当前空间创建隔离任务分支（内部空间 + `session_worktrees` 记录），任务完成后可提交、合并回基础分支并清理 worktree；对应接口与前端弹窗、徽标、确认流程齐备。
- **审批续跑与联网/模型选择优化**：命令审批恢复链路与联网搜索、模型选择相关体验在本版同步收敛，相关单测与真实接口验收脚本已补齐。

### 并行子智能体与协作分派

- **同回合多 `task` 并行**：`max-parallel` 可配置，工作区写操作加锁，支持全量取消；子任务在独立上下文中执行，只回传结案报告。
- **子任务持久化与只读详情**：子任务记录落库，支持从消息内分派块 / 输入框上方运行面板点开只读子对话；子任务产物自动登记。
- **过程展示收敛**：思考流只保留轻量标识，消息内新增子任务分派块，输入框上方显示运行中子任务；同步收敛 Git 状态查询与重复请求、放宽 API 限流。
- **测试与规格**：补充子智能体并行/取消/持久化相关单测、`tests/seeds/subagent-parallel.mjs` 与需求验收文档。

### 工作台创意批次

- **待我处理收件箱**：顶栏铃铛（带数量角标）打开右侧抽屉，聚合「待确认命令」与「待确认计划」；点击事项切到对应入口并打开会话。导航轨道「对话」「空间」显示待处理状态点。接口 `GET /api/inbox`。
- **今日简报与每日灵感**：欢迎页抽取为 `ChatWelcome`，新增今日简报（待处理数量 / 事项）与按时段、入口、最近会话生成的每日灵感；同一天内稳定，点击可打开会话或直接发送。
- **专注模式**：顶栏按钮 / 命令面板 / `Ctrl(⌘)+Shift+F`；隐藏顶栏、导航轨道与会话侧栏，正文列收窄；右下角「退出专注」退出，状态持久化。
- **强调色预设**：主题菜单底部新增 极光 / 青瓷 / 琥珀 三套强调色（深浅主题各成对定义）；背景辉光与欢迎页光晕随强调色一起变化。
- **会话沉淀为技能 / 工作流**：会话头「更多」→ 模型提炼草稿 → 弹窗确认（技能可改标识/正文；工作流需选择执行专家并可增删步骤）→ 走现有 `POST /api/skills` / `POST /api/workflows` 保存。费用分别记 `skill_distill` / `workflow_distill`。
- **记忆注入透明清单**：输入框上方「本轮记忆 N」浮层，按当前提问/专家预览将注入的长期记忆（将注入 / 本轮排除 / 超出预算）；可临时排除，发送时随 `excludeMemoryIds` 下发，只影响当前会话。
- **双模型并排对比**：输入区按钮，同一问题并行问两个 `CHAT` 模型，结果按 Markdown 渲染，带耗时条与「采用为草稿」；单边失败不拖垮另一边，费用记 `model_compare`，不写入会话历史。
- **运行时间线**：思考流头部用形状区分步骤类型（空心环=思考 / 实心点=工具 / 菱形=子任务），运行中脉冲，结束后显示归类摘要（如「读取 3 · 修改 2 · 执行 1」）。
- **长内容阅读抽屉**：长回答（>1200 字符或 >40 行）出现「阅读」按钮；`MessageReaderDrawer` 复用 `useMarkdown` + 气泡样式渲染富文本，支持目录跳转、13–19px 字号调节与「复制 Markdown」。
- **样式打磨**：记忆清单改为浮层不顶起输入区；工作流/技能/对比弹窗居中且内容区滚动、底部按钮固定；双模型对比 Markdown 渲染；窄屏顶栏隐藏用户名/角色；OpenCode 模型在下拉中单独分组。

### 模型与网关

- **OpenCode Go 新增 6 个内置模型**：`glm-5.4`、`kimi-k3.1-pro`、`kimi-k3.2-flash`、`minimax-m4`、`step-5`、`deepseek-v4.1-flash-fast`，均声明视觉与工具能力，思考档位通过 `reasoning_effort` 下发，默认档 `high`。
- **统一收拢**：7 个 OpenCode 模型集中在 `agent-models.yml` 的 OpenCode Go 区块，共用 `OPEND_CODE_API_KEY` 与网关入口；模型下拉新增独立「OpenCode」分组，不再与其他平台模型混排。
- **实测范围**：新模型经 OpenCode Go 网关冒烟及 DrWork `/api/chat/compare` 真实调用验证；双模型对比测试仅使用 DeepSeek 模型。

### 可观测性与性能

- **健康度查询加速**：`llm_call_logs` 新增 `health_steps_json` 列，`LlmCallLogWriter` 写入时只保存 `rag` / `web` 步骤；检索健康 / 联网健康 / 联网用量不再加载、解析数百 MB 的完整 `steps_json`。
- **实测耗时**：`/api/retrieval-health/overview?days=30` 由 12–20s 降至约 **0.11–0.59s**；`/api/web-health/overview` 约 15.5s → **0.25s**；`/api/web-health/usage` 约 10.2s → **0.09s**。
- **兼容旧数据**：未回填 `health_steps_json` 的旧行回退读原 `steps_json`（正确但较慢）；回填 SQL 见 `docs/sql/v4.0_schema.sql` 末尾注释。
- **柱状图修复**：检索健康 / 联网健康图表改为读取当前主题令牌的实际色值（ECharts Canvas 不认 CSS 变量），修复悬停时柱子消失；图例移至顶部居中，不再压住日期标签。

## 📦 技术栈

| 层 | 技术 |
|---|---|
| 后端 | Spring Boot 3.3.5 · Java 17 · WebFlux · Spring Data JPA · PostgreSQL 16 (+pgvector) |
| AI 框架 | LangChain4j 1.19.0（core）+ 1.19.0-beta29（community） |
| 前端 | Vue 3 · Vite 5 · Element Plus · Pinia · ECharts · Monaco Editor · `@pierre/diffs`（Shiki）· 自建设计令牌层 |
| 协议 | SSE 流式 · REST · Function Calling · OpenAI 兼容 / OneClick AMD / OpenCode 网关 |
| 沙箱 | opensandbox-server（自托管，可选；技能脚本强制隔离执行） |
| 可观测 | Micrometer Tracing · Zipkin · Prometheus · Actuator |
| 测试 | JUnit 5 · Mockito · Testcontainers（`mvn verify`）· `node --test` · `tests/api-smoke.mjs` |

## 🚀 升级说明

- **执行 `docs/sql/v4.0_schema.sql`**：本版追加 `llm_call_logs.health_steps_json` 列。已有部署库升级后建议按脚本末尾注释回填历史日志；不执行回填也能工作（旧行回退解析原 `steps_json`，仅首次查询较慢）。
- **无新增必填环境变量**；OpenCode 模型复用现有 `OPEND_CODE_API_KEY`。
- **新能力均为按需入口**：技能/工作流沉淀在会话「更多」菜单；双模型对比与记忆清单在输入区；待我处理在顶栏铃铛。
- **数据库迁移**：`ddl-auto=update` 会补列但不带 COMMENT，规范仍以 `docs/sql/v4.0_schema.sql` 为准。
- **前端构建**：Node 18+；`cd frontend && npm install && npm run build`。

## ✅ 验证

- 后端：`mvn -q -o compile -DskipTests` 通过；`mvn -q -o test` 全量测试通过（exit 0）。
- 前端：`npm run lint`、`npm run test`、`npm run build`、`npm run size` 通过。
- 真实浏览器（Edge）验证：待我处理（真实待确认计划数据 + 跳转会话）、技能/工作流沉淀（生成草稿并保存）、记忆清单预览与排除、双模型对比（仅 DeepSeek：`deepseek-v4.1-flash-fast` / `deepseek-v4.1-flash`）与采用为草稿、运行时间线、长内容富文本阅读抽屉、强调色氛围、记忆浮层不顶起输入区、检索健康柱状图悬停。
- 健康度接口实测：`scannedLogs=267, ragCalls=35`、`webCalls=60`，数据与优化前一致。

## ⚠️ 已知限制

- 双模型对比按设计只做一问一答，不携带会话历史、知识库或工具上下文。
- 记忆排除只验证了预览接口与前端排除状态，未用完整对话反查实际注入内容。
- 命令审批（`exec_approval`）类型没有真实待审批数据参与收件箱端到端验证，仅验证了待确认计划（`plan_confirmation`）。
- 长内容抽屉不自动识别宽表格/大图并改写到侧栏，只对长文本提供完整阅读入口。
- 健康度旧数据回填需要手工执行一次 SQL；未回填时旧日志回退解析完整 `steps_json`，可能较慢。
- 单机定位：个人本地单实例，不做跨进程锁 / 租约 / 租户配额；`/actuator/health` 因远程模型探测可能显示 DOWN，业务接口不受影响。

## 📝 说明

V4.2 把 DrWork 从「能对话、能干活」推进到「能长期协作」：分支/Worktree 让改动彼此隔离，并行子智能体让复杂任务可以拆分，收件箱与简报把「需要我拍板」的事项收拢，技能/工作流沉淀与记忆清单让一次会话的经验可以复用、可审计；同时把健康度这类查看类接口从十几秒压到毫秒级。

详细改动与验收记录见 [`docs/03-设计与实现/09-创意批次-收件箱与技能沉淀.md`](../03-设计与实现/09-创意批次-收件箱与技能沉淀.md)，前一版本说明见 [`RELEASE-v4.1.0.md`](RELEASE-v4.1.0.md)。
