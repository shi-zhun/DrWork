# DrWork v4.1.0

基于 Spring Boot + WebFlux + Vue 3 的个人多模态 AI 助手工作台。V4.1 完成更名（原 dcdr-agent → **DrWork**，包名 `com.drwork.agent`）与一轮系统性加固：账号与游客边界、技能体系改为 `SKILL.md` 文件包并强制 OS 隔离执行、模型注册表改为逻辑主键化、专业代码/diff 渲染与整文件侧栏、回答 Token 全轮明细，以及创作项目整包导入导出。

> 发布日期: 2026-12-25 ｜ 对应分支: `feature/v4.1.0` ｜ 前序里程碑: [v4.0.0](RELEASE-v4.0.0.md) ｜ 需求基线: [02-需求规格说明书.md](../01-产品与需求/02-需求规格说明书.md)
>
> 本版未单独立规划文档，逐项改动、根因与防复发记录见 [`docs/bugs/BUGS-v4.1.md`](../bugs/BUGS-v4.1.md)；技能重构规格见 [`specs/skills-refactor/SPEC-skill-core.md`](../../specs/skills-refactor/SPEC-skill-core.md)。

## ✨ 核心特性

### 品牌与平台

- **产品更名 DrWork**：Java 包 `com.dcdr.agent` → `com.drwork.agent`，Maven 坐标 `com.drwork:drwork-agent:4.1.0`，启动类 `DrWorkApplication`，前端包名 `drwork-agent-frontend`
- **助手人设统一为 Dr（多肉）**：提示词、欢迎语与品牌叙述同步；数据库、容器名、JWT issuer、日志文件等基础设施标识保持不变，存量环境可直接衔接
- **新品牌标识**：多肉莲座 13 叶黄金角螺旋标识（完整版 / 小尺寸版 / 渐变 favicon），替换旧版方括核心图标
- **静态演示站**：`demo-site/` 零框架依赖构建，自动从主仓同步版本、测试数、发布说明与真实截图（含新增空间模式截图），`demo-src/` 作为可复用来源

### 账号、游客与安全加固

- **注册人机验证升级**：滑块（落点 + 轨迹校验）+ 浏览器 PoW（SHA-256 工作量证明）+ 注册/签发接口按 IP 滑动窗口限频；验证先于用户名唯一性校验，失败尝试也计数；两个开关独立、关闭即回到上一版
- **登录与凭据防枚举**：双维锁定、响应时序抹平、禁用账号验密后不暴露差异、三处密码复杂度口径统一、首个 admin 初始化竞态用事务外锁收口
- **游客展示模式**：`POST /api/auth/guest` 签发短期 `role=guest` Token，`GuestRestrictionWebFilter` 拦截上传 / 文生图 / 知识库与工作流写入，全站每日对话额度；`guest-mode` 下非管理员工作区强制 READ 档位 + 根目录白名单，提档与开命令执行一律 403；**默认关闭**，按需设 `AGENT_GUEST_ENABLED=true`
- **归属与越权收口**：聊天链路会话 / Agent / 知识库三重归属校验，工作流执行、会话挂载、`stop` / `interject`、模板克隆、创作 `projectId` 同步校验，越权统一 404
- **Token 可作废**：`users.token_version` + `access_token_revocations` 作废边界落库，登出 / 改密 / 禁用 / 降级 / 重置统一失效 Refresh Token
- **工作区与命令执行加固**：`workspace_search` 逐文件过 deny + 符号链接真实路径校验，deny 名单覆盖 `application-local.yml` / `*.env`；命令审批凭证密钥化 + 30 分钟过期；子进程环境白名单；黑名单守卫补引号 / 赋值 / `git` 全局参数等绕过形态；容器运行用户可配并默认 `nobody`
- **外呼与下载守卫**：统一 `OutboundUrlGuard`（全部解析地址公网校验）+ `GuardedDownloader`（逐跳校验 + 流式限额），网页抓取 DNS 绑定解析，自定义模型 `baseUrl` 默认拦截私网，生成媒体流式限额落盘
- **前端与配置加固**：新窗口查看 Blob 改 sandbox 查看器，全站 URL 协议白名单，CSP / HSTS，Actuator / Swagger 仅管理员，Webhook secret 必填并哈希化，DB 口令改 `.env` 必填注入并绑环回，上传流式限额，异常与 LLM 请求体日志脱敏；文件保留期清理器与 Mermaid 输出 DOMPurify

### 技能体系重构（SKILL.md 文件包）

- **文件为运行时真相**：技能由 `SKILL.md` 目录包描述，三级发现（内置只读 / 工作区 / 用户级），扫描 + 短 TTL 缓存即时生效，旧 `skill_definitions` 表停用并删除
- **内置技能随包发布**：`skills-builtin/` 提供代码评审、会议纪要、需求规格、周报四个 `SKILL.md` 包（含 `references/` 资源）
- **整包 ZIP 导入导出**：对外导入 / 导出改为完整 ZIP，资源路径做硬化校验；技能市场接入 SkillHub 整包下载，下载失败降级为元数据骨架
- **对话内技能工具**：`skill_install`（先搜索后安装，只接受本会话最近一次搜索返回的 name，安装复用市场整包落盘、不执行脚本）与 `skill_run`
- **脚本强制 OS 隔离**：`scripts/` 下脚本后缀不限，按 `script-interpreters` 映射解释器；绑定空间时在挂载空间根的隔离容器内执行（复用空间档位 / 执行开关 / 审批门 / 审计），未绑定空间时走 opensandbox 一次性容器（禁网 / 非 root / 配额 / 超时 / 并发闸 / CodeGuard / 审计）；容器不可用直接失败，**绝不退回宿主执行**
- **技能管理界面重构**：新增技能编辑弹窗、来源标识与错误摘要格式化，市场与专家页同步适配

### 模型体系与可靠性

- **模型逻辑主键化**：`name` 仅作展示名可随时改；`model` 作为内置逻辑主键（自定义模型固定 `custom:<uuid>`）贯通注册表、路由、会话、专家、定时任务、工作流、消息、成本、熔断与前端选择器；Provider 新增 `getKey()`，`/api/models` 下发 `key`；`default-chat` 启动时校验并告警，存量标识通过迁移 SQL 回填
- **思考方言与网关适配**：思考方言收敛为后端枚举并随 `/api/models/thinking-dialects` 下发，兼容聚合网关 `reasoning` 字段归一化；新增 `provider: opencode` 网关标识，自动附带 OpenCode 会话头与 User-Agent，接入 OpenCode 模型
- **上游失败友好化**：新增 `MODEL_RATE_LIMITED`（429 / 并发已满 / 限流关键字，解析并钳制重试秒数 1–300）与 `MODEL_AUTHENTICATION_FAILED`（401 / 无效 Key）短文案；上游原始 JSON 只进 WARN 日志，不再原样透传给用户
- **Embedding 配置收敛**：统一到 `agent.rag.embedding`，注册表按逻辑主键工作，`default-embedding` 启动校验
- **重排自动降级**：`ScoringModel` 改为 `ObjectProvider` 按需获取，未配置重排引擎时自动跳过重排、检索退回向量 + BM25 混合路径；仓库默认 `rerank.enabled=false`

### 创作模式

- **项目整包导出 / 导入**：按项目导出可再次导入的 ZIP（`manifest` + `generations` + 结果 / 参考图 / 尾帧），导入重建项目、记录与本地文件；新增 `agent.storage.project-package-max-bytes`（默认 1GB）与流式 zip bomb 防护；视频尾帧参考图补落库
- **参数配置化**：图片 / 视频比例统一为 6 项图标卡片（1:1 / 4:3 / 3:4 / 16:9 / 9:16 / 21:9），共享受理映射并兼容历史 `size` 反推；新增图片 `seed`；视频时长按模型 `durations` 下发（可灵 / 万相 / AMD 等），换模型自动回落可用值
- **新协议 Provider**：新增 OneClick AMD 图片 / 视频协议（`POST /v2/{image,video}_generation` + 轮询 + 预签名 URL），并接入自定义模型协议预设与元信息校验
- **调用链可见**：创作 Worker 接入 `llm_call_logs`（`begin/bind/recordTool/fail/summary`，来源 `SessionSource.CREATIVE`），调用链日志页新增「创作生成」筛选
- **体验修复**：详情弹窗关闭按钮改用主题令牌（浅色主题可见）、标题改显示模型、隐藏空提示词；「套用参数」补齐提示词 / 尺寸 / 模型 / 比例 / seed / 时长并用记录字段兜底历史存量；`paramsJson` 补齐字段

### 对话、工具与产物体验

- **工具步骤展示实际效果**：读文件显示实际行区间与总行数；改 / 写 / 删文件按 `opId` 拉取结构化 diff 并支持撤销；流式 `tool_result` 新增 `opId`（压缩前提取），刷新后由 `ToolInvocationEnricher` 回填结果与 `opId`，展开内容与流式阶段一致
- **工具结果治理对齐「清旧不砍新」**：窗口内工具结果 token 超预算时即使 `cache-first` 在缓存窗内也强制 microcompact 清理旧只读结果；移除 `window-floor-length` / `allowanceForRound`，本轮新结果只受单条上限约束，总量由 `memory.compaction` 兜底；默认最大工具轮次与子智能体轮次均上调至 500（可配）
- **产物声明与撤回**：`present_files` 可在文件确认后立即声明，不必等任务收尾；支持同路径重申更新、`remove` 参数移除声明；后端按 `(sessionId, pathKey)` 物理删除声明行；前端收到 `present_files` 结果即刷新产物 store
- **产物 HTML 预览**：新增工作区预览端点与短时预览令牌（默认 30 分钟，仅绑定 workspaceId，类型独立于 Access Token），按路径 READ 校验 + 扩展名白名单 + 单文件上限流式返回正确 MIME 与预览专用 CSP，iframe 保持无 `allow-same-origin` 的 sandbox
- **专业代码 / diff 渲染**：新增 Monaco 只读查看器（按扩展名懒注册语言，主题跟随 `data-theme`）与 `@pierre/diffs` 统一 patch diff 渲染（Shiki 高亮）；旧文本 diff 降级为只读列表；右侧整文件侧栏（多页签 + 工作区目录树 + 只读 Monaco）与产物面板互斥；产物面板新增目录树
- **回答 Token 明细**：`TokenDetail` 按全轮汇总输入 / 输出 / 缓存 / 思考拆分与逐次调用明细，流式最终块与消息实体同步落库，前端弹出层展示；`docs/sql/v4.0_schema.sql` 追加对应列
- **上下文窗口口径统一**：本机覆盖 > 模型声明（且不超过模型窗口），统一作用于 `/api/chat/context-limit`、会话占用与对话请求；旧用户级限额仅作兜底；占用圆环与模型徽标统一 1024 进制并移除重复设置下拉
- **工作区编辑诊断**：`workspace_edit` 0 命中时忽略行首尾空白二次比对，给出相似行号与缩进差异（如空格数差异），只诊断不自动改文件；字节限额配置改用 `DataSize` 单位写法（`2MB` / `500MB`）
- **工作区搜索接入 ripgrep 加速**：`workspace_search` 新增 `agent.workspace.search.*`（`engine=auto` 默认）：有 `rg` 时以固定参数 `rg --vimgrep` 只找命中行号，拒绝名单 / 真实路径 / 大小限制复检与编码解码、上下文渲染仍由 Java 完成；`rg` 缺失、正则不兼容或启动失败自动回退原 Java 扫描，超时强杀子进程并提示缩小范围；Docker 运行时安装 `ripgrep`，项目自带 Windows x64 `rg 16.0.0`，`engine=java` 可强制不拉起子进程
- **稳定性修复**：追问建议在主回答失败 / 中断时不再请求，前端仅在 `done && !fatalError` 触发；`useChatStream` 发送准备阶段互斥锁修复图片上传期间重复发送；切换会话自动收起产物抽屉；选中会话操作按钮重叠修复；工具图标按读 / 写 / 改 / 删 / 执行 / 交付分动作区分

### 前端视觉体系

- **浅色主题改中性黑白风**：近白底色 + 灰分面 + 按钮蓝，Element Plus 与查看器令牌同步；新增 `docs/03-设计与实现/08-前端视觉风格.md` 作为唯一规范
- **全站交互层 `interactions/uiFx.js`**：卡片聚光灯与弹簧倾斜、磁吸、光晕光标、点击涟漪、蓝色箭头指针、EP 页签自动滑块与 `data-seg` 分段滑块；登录页新增亮 / 暗双配色 `FluidCanvas`
- **欢迎页与动效**：品牌三色 conic 光晕、元素交错入场、快捷卡聚光灯跟随、极光背景缓慢漂移，遵循 `prefers-reduced-motion`
- **字体与下拉治理**：常规密度启用 ClearType 子像素、高分屏灰度平滑；修正 `@font-face` 字重注册；等宽字体栈补中文字体回退；全站原生 `<select>` 收编为 `el-select`；监控 / 成本 / 联网健康页卡片尺寸与圆角统一
- **开发辅助技能**：引入上游 `ui-ux-pro-max` 设计情报技能（`dev-skills/vendor/ui-ux-pro-max/`），`sync-skills.mjs` 新增 opencode 工具映射

## 📦 技术栈

| 层 | 技术 |
|---|---|
| 后端 | Spring Boot 3.3.5 · Java 17 · WebFlux · Spring Data JPA · PostgreSQL 16 (+pgvector) |
| AI 框架 | LangChain4j 1.19.0（core）+ 1.19.0-beta29（community） |
| 前端 | Vue 3 · Vite 5 · Element Plus · Pinia · Monaco Editor · `@pierre/diffs`（Shiki）· 自建设计令牌层 |
| 协议 | SSE 流式 · REST · Function Calling · OpenAI 兼容 / OneClick AMD / OpenCode 网关 |
| 沙箱 | opensandbox-server（自托管，可选；技能脚本强制隔离执行） |
| 可观测 | Micrometer Tracing · Zipkin · Prometheus · Actuator |
| 测试 | JUnit 5 · Mockito · Testcontainers（`mvn verify`）· `node --test` · `tests/api-smoke.mjs` |

## 🚀 快速开始

```bash
# 根目录 .env（本地运行与 docker compose 共用）
JWT_SECRET=<64 位随机十六进制>
MODEL_API_KEY_SECRET=<另一份 64 位随机十六进制>
DB_PASSWORD=<数据库口令，本版起必填>

# 后端（Java 17 + Maven）
mvn spring-boot:run

# 前端（Node 18+）
cd frontend && npm install && npm run dev
```

建库脚本按版本顺序执行：`sql/v2.0_schema.sql` → `v3.0` → `v3.1` → `v3.2` → `v3.3` → `v3.4` → `v4.0`。
`v4.0_schema.sql` 已追加 V4.1 内容（技能旧表清理、Token 明细列、模型标识回填等），脚本全部 `IF NOT EXISTS` / 可重复执行。
存量已部署库不会自动重跑初始化脚本，升级时需手工执行一次 `docs/sql/v4.0_schema.sql`。

## 🔄 升级说明

- **执行 `docs/sql/v4.0_schema.sql`**
  - 删除旧 `skill_definitions` 表（旧数据不迁移；需要保留的技能请先导出或改放进 SKILL.md 目录包 / 市场重装）
  - 补充消息 Token 明细相关列、安全审查所需的 `token_version` 列与 `access_token_revocations` 表
  - 按映射表回填旧模型 `name`（如 `deepseek-chat`）→ 新逻辑主键（如 `DeepSeek-V4.1-Flash` / `deepseek-v4.1-flash`）
- **包名与坐标变更**：`com.dcdr.agent` → `com.drwork.agent`，启动类 `JavaAgentApplication` → `DrWorkApplication`，Maven 坐标 `com.drwork:drwork-agent:4.1.0`；外部脚本、Dockerfile、IDE 运行配置如引用旧类名 / 旧坐标需同步。数据库表名、容器名、JWT issuer、日志文件等运行时标识未改
- **模型配置改为逻辑主键**：`agent.models.default-chat` 等引用填 `agent-models.yml` 的 `model`（如 `deepseek-v4.1-flash`），不是展示名 `name`；本版默认对话模型 `deepseek-v4.1-flash`，追问建议默认模型同步指向它；`name` 现在可自由修改
- **`.env` 新增必填 `DB_PASSWORD`**：未配置会拒绝启动；已有数据卷请填现有库口令衔接（本机 `.env` 已按现状补齐，不随仓库提交）
- **游客模式默认关闭**：需要对外展示时显式设置 `AGENT_GUEST_ENABLED=true`，并按需调整每日额度与 `guest-mode` 工作区边界
- **安全策略生效项**：Webhook 新建必须提供 secret；Actuator / Swagger 需管理员 Token（Prometheus 抓取同步带 Token）；旧待确认命令审批卡片因凭证密钥化失效，需重新确认；自定义模型 `baseUrl` 默认禁止私网地址
- **搜索与重排默认值**：`agent.rag.retrieval.rerank.enabled` 随仓默认 `false`（未配重排引擎 Key 时自动降级）；`agent-tools.web.provider` 默认 `searxng`，使用 DeepSeek 搜索时显式覆盖
- **技能脚本解释器**：技能包若含 `scripts/`，需确认 `script-interpreters` 已映射所需后缀；技能运行依赖 opensandbox / 工作区隔离容器，容器不可用时脚本会直接失败
- **答案 Token 明细**：依赖 `messages` 新增列，未执行 SQL 时 `ddl-auto=update` 会补列但不带注释

## ✅ 验证

- `mvn -q -o compile -DskipTests` 通过
- `mvn -o test`：**1374 条，4 失败，4 跳过**；4 条为已知基线失败，与本版改动无关（`PermissionTest.guestOnlyHasChat`、`SkillDiscoveryTest.sessionWorkspaceResolutionAndBucketIsolation`、`SkillFormatTest.resourcePathHardening`、`SkillInstallToolTest.conflict409DistinguishedFromAlreadyInstalled`，明细见 `BUGS-v4.1.md`）
- 前端 `npm run lint`、`npm run test`（**139 条通过**）、`npm run build` 通过

## ⚠️ 已知限制

- **4 条后端单测基线失败**：在 v4.1 施工期间即存在，修复留待后续（不影响 `mvn compile` 与运行期功能）
- **技能脚本强依赖隔离容器**：未绑定工作区需 opensandbox-server 可用，绑定工作区需容器后端可用；不可用时直接失败，不提供宿主降级
- **旧技能数据不迁移**：`skill_definitions` 删除后旧技能配置与 JSON 包需重新导入为 SKILL.md 目录包
- **HTML 预览为短时令牌**：默认 30 分钟过期，过期后重新打开产物自动换新；预览路径仅限白名单扩展名与单文件上限
- **Monaco / Shiki 体积**：均按需动态加载，不占首屏，但首次打开完整文件或 diff 会加载较大资源块
- **创作参数回填不包含参考图**：参考图 / 尾帧 base64 不入库，详情「套用参数」会提示无法回填
- **上游模型报错短文案**：限流与 401 已友好化，其他类型的上游原文仍可能通过通用错误路径出现
- **单机定位**：个人本地单实例，不做跨进程锁 / 租约 / 租户配额
- **健康检查可能显示 DOWN**：`/actuator/health` 探测所有远程模型 Provider，全部不可达即判 DOWN，业务接口不受影响

## 📝 说明

V4.1 是一次「从能用到可信」的版本：在 V4.0 的双模式与工具闭环之上，先把安全边界补齐（归属、Token 失效、外呼守卫、游客与只读工作区），再把技能从数据库行变成可评审、可分发、可隔离执行的 `SKILL.md` 文件包，并把模型标识从展示名解耦为逻辑主键。前端则围绕「读懂代码与改动」补齐了 Monaco / 结构化 diff / 整文件侧栏，以及回答级 Token 明细与创作项目整包迁移。

详细改动与踩坑记录见 [`docs/bugs/BUGS-v4.1.md`](../bugs/BUGS-v4.1.md)，前一版本说明见 [`RELEASE-v4.0.0.md`](RELEASE-v4.0.0.md)。
