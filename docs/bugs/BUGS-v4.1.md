# V4.1 BUG 与踩坑记录

> 新版本分卷（2026-12-11 起）。条目模板见根目录 `BUGS.md`。

### [安全审查] 全仓安全审查的一批漏洞集中修复（2026-12-11）

- **状态**：✅ 已修复（已提交）
- **现象**：一次四路并行安全审查（认证/RBAC、文件与命令执行、SSRF/外呼、前端与配置）确认的问题：
  聊天链路可借他人会话/Agent/知识库（IDOR）；工作流执行不验归属；Refresh Token 登出/改密/禁用不失效；
  `workspace_search` 可绕过 denyRead 读出 `.env`； deny 名单漏 `application-local.yml`/`*.env`；
  命令审批凭证是可自算的公开哈希；生成图下载可被重定向打到内网且全量读回显；
  自定义模型 baseUrl 无校验、网页抓取只拦 IP 字面量；「新窗口打开」同源 Blob 可偷登录 Token；
  来源 URL 未做协议过滤进 `href`；游客黑名单可绕每日额度且默认配置开着游客模式；
  数据库口令随仓硬编码 + 5432 全网卡发布；Webhook secret 可选明文；推送机器人 Key 进日志；
  Actuator 指标匿名可达；异常信息与 LLM 请求体全文进日志/响应。
- **根因**：三类共性问题——① 归属校验只做了"管理端 CRUD"、漏了"借道入口"（chat 请求里的
  sessionId/agentId、会话挂载的 kbId、工作流 execute）；② 防御口径不一致（同一类外部 URL 三处
  守卫强度不同、deny 名单与遍历面不对齐）；③ 无状态 JWT 的失效语义只做了 Access 侧、没做 Refresh 侧。
- **修复**：逐项收口（明细见各文件注释与本次提交说明）：编排层会话/Agent/KB 三重归属、搜索逐文件
  过 deny+符号链接真实路径校验、Token 版本（`users.token_version`）+作废边界落库、审批凭证密钥化
  +30 分钟过期、统一外呼守卫（含 DNS 解析校验）+生成媒体流式限额落盘、游客改允许清单且默认关、
  DB 口令改 `.env` 必填注入、Webhook secret 必填哈希化、前端 Blob 查看器与 URL 协议白名单、
  CSP/HSTS、Actuator/Swagger 仅管理员、上传流式限额、全局限流默认开。
- **防复发**：新增/更新单测覆盖验证码轨迹末点绑定、审批 token 伪造/过期、注册限频、Token 版本作废
  路径（AuthRegisterCaptchaTest 等）；`docs/sql/v4.0_schema.sql` 末段补 `token_version` 列与
  `access_token_revocations` 表（IF NOT EXISTS 可重复执行）。
- **残余补齐（同日第二轮）**：容器命令运行用户可配并默认 nobody（`agent.workspace.exec.container.run-as-user`，
  Linux bind mount 需目录对该 uid 可写）；文件保留期清理器（`agent.storage.retention-days`，默认 0=关）；
  web_extract 的 DNS 绑定解析（`PublicAddressNameResolver`，解析即校验同一批地址，公网 HTTPS 已实测可达）；
  Mermaid 输出叠加 DOMPurify。本机 `.env` 已按要求补齐 `DB_PASSWORD`（沿用现有库口令、无痛衔接）
  与随机 `REPL_PASSWORD`，具体值不入仓库。
- **部署注意**：① 本地/容器启动需在根目录 `.env` 补 `DB_PASSWORD`（已有数据卷填现有口令即可衔接，
  本机 `.env` 已补齐）；
  ② 游客模式默认关，需要时设 `AGENT_GUEST_ENABLED=true`；③ 命令审批的旧待确认卡片在升级后失效
  （凭证改密钥化），重新确认即可；④ Actuator 的 Prometheus 抓取需带管理员 Token。

### [模型配置] 改模型展示名后报「对话模型不存在: deepseek-chat」（2026-12-19）

- **状态**：✅ 已修复（随本次提交）
- **升级必做**：已部署的库不会自动重跑 `v4.0_schema.sql`（initdb 只在空数据卷执行），存量模型标识仍是旧
  `name`。升级后需手工执行一次：`psql -h <host> -U <user> -d <db> -f docs/sql/v4.0_schema.sql`
  （脚本全部可重复执行）；未执行前，引用旧 name 的会话/专家/定时任务仍会 404。
- **现象**：`agent-models.yml` 里把 `deepseek-chat` 改名为 `deepseek-chat-flash-1214` 后，对话接口返回
  `系统错误: 对话模型不存在: deepseek-chat`。
- **根因**：`ModelRegistry` 以配置 `name` 作逻辑主键，而 `application.yml` 的 `default-chat`、`sessions.model`、
  `agent_definitions.model`、`scheduled_tasks.model` 等全部按 `name` 强制关联；改名即断链。
  且 `getDefaultChatProvider` 找不到配置名时会静默回退首个模型，启动阶段不暴露问题。
- **修复**：按「`name` 只做展示、`model` 做内置逻辑主键（自定义模型固定 `custom:<uuid>`）」重构全链路：
  Provider 接口新增 `getKey()`，注册表/路由/会话/Agent/定时任务/工作流/消息/成本/熔断/前端模型选择全部改用
  逻辑主键；`/api/models` 增加 `key` 字段、`name` 只做展示；`default-chat` 改填 `model`；
  `ModelAutoConfiguration` 启动时校验 `default-chat` 是否指向已注册模型并告警；
  `docs/sql/v4.0_schema.sql` 追加旧 `name` → 新 `model` 的存量迁移 SQL；`localStorage` 里按旧标识存的
  思考档位/上下文覆盖按旧键迁移到新主键（改过展示名的 DeepSeek 走显式映射表）。
- **防复发**：`ModelRegistry` 对同类型重复逻辑主键覆盖告警；`default-chat` 指向未注册 key 启动告警；
  迁移脚本可重复执行；前端 `resolveModelBrand`/`labelOf` 单测与后端相关单测已更新。

### [模型调用] 上游 429/并发已满时把整段 JSON 原样显示给用户（2026-12-21）

- **状态**：✅ 已修复（已提交）
- **现象**：对话流式返回 `[错误] 流式调用失败: {"detail":{"error":{"message":"Model 'DeepSeek-V4.1-Flash' is at capacity; ...","type":"rate_limit_error","code":"model_concurrency_rate_limit_exceeded"}}}`，
  用户看不懂也无法判断该等多久、要不要换模型。
- **根因**：`LangChain4jChatProvider#stream` 的 `onError` 只单独识别了余额不足，限流/模型繁忙落进通用
  `MODEL_ERROR` 分支，把 `error.getMessage()`（含上游完整英文 JSON）原样封成 error chunk 下发；
  `OpenAiCompatibleChatProvider` 的流式 `onErrorResume` 与两个 Provider 的同步 catch 同样如此。
- **修复**：`ModelCallFailures` 新增 `isRateLimited`（框架 `RateLimitException`、HTTP 429、错误体关键字如
  `rate_limit_error`/`at capacity`/`model_concurrency_rate_limit_exceeded` 三条线）、`retryAfterSeconds`
  （解析 `retry in N seconds` / `N 秒后重试`，钳到 1~300 秒）与统一的 `rateLimitedText`；两个 Provider 的
  流式/同步路径在余额不足之后新增限流分支，下发独立错误码 `MODEL_RATE_LIMITED` 与
  `模型当前繁忙（并发已满或触发限流），请 5 秒后重试，或切换其他模型` 这类短文案，上游原文只进 WARN 日志
  （带错误类型、建议等待秒数与截断原文）。
- **防复发**：`ModelCallFailuresTest` 新增 3 项回归：并发已满错误体识别与秒数解析、429 状态码/中文提示与文案
  不含上游原文、429 + `insufficient_quota` 仍优先判余额不足。

### [追问建议] 主对话失败后仍继续请求追问建议（2026-12-22）

- **状态**：✅ 已修复（后端已提交；前端随技能重构改动一并提交）
- **现象**：主对话失败（如上游 429/5xx、空回答）后，回答末尾仍会继续发出 `POST /api/chat/follow-ups`
  请求；既有前端在 `onDone` 里无条件触发（仅挡了中断），后端也会把最后一条 `error=true` 的失败助手消息
  当成正常回答送去生成建议。
- **根因**：失败路径的 SSE 只发 `error` 块后 `complete`（不带 `done` 块），前端 `onDone` 仍照常调用
  `onRoundDone`；`FollowUpSuggestionService.suggest` 取最后一条 assistant 消息时未检查 `error` / `interrupted`
  标记，失败文案（`模型调用失败: ...`）也会被当作回答拼进提示词。
- **修复**：前端 `useChatStream` 在流式回调里记录本轮是否收到 `done` 及终止性 `error` 码
  （工具级可恢复错误 `TOOL_ERROR` / `IMAGE_GEN_ERROR` 之后仍会正常出完整回答并发 `done`，不置错误标记），
  仅 `done && !fatalError` 且未中断时触发 `onRoundDone`；后端 `FollowUpSuggestionService` 在调用模型前检查最后一条
  助手消息的 `error` / `interrupted` 标记，命中直接返回空列表，不调模型也不记账。
- **防复发**：`FollowUpSuggestionServiceTest` 新增「失败助手消息」「中断助手消息」两项回归，断言不调用模型、
  不记成本/调用链日志；前端对错误码判定逻辑补纯函数单测覆盖 `TOOL_ERROR` 不误杀场景。

### [模型调用] 上游 401「Invalid bearer token」原文透传给用户（2026-12-22）

- **状态**：✅ 已修复（已提交入库）
- **现象**：对话流式返回 `[错误] 流式调用失败: {"detail":"Invalid bearer token"}`，用户既看不懂，
  也判断不出是 Key 没配、填错还是过期。
- **根因**：`ModelCallFailures` 只识别余额不足、限流、超时与中断；上游 401 鉴权失败落进通用
  `MODEL_ERROR` 分支，`LangChain4jChatProvider#stream` / `OpenAiCompatibleChatProvider#stream`
  把 `error.getMessage()`（上游完整 JSON）原样封成 error chunk 下发。与上一条 429 原文透传同源。
- **修复**：`ModelCallFailures` 新增 `isAuthenticationFailed`（401 / `invalid bearer token` /
  `invalid api key` 等关键字）与统一文案 `authenticationFailedText`；两个 Provider 的流式/同步
  失败路径在余额不足、限流之后新增鉴权分支，下发独立错误码 `MODEL_AUTHENTICATION_FAILED` 与
  "模型 API Key 无效或已过期，请检查对应模型的密钥配置后重试"短文案，上游原文只进 WARN 日志。
- **防复发**：`ModelCallFailuresTest` 新增 3 项回归：401 识别与文案不含原文、错误体关键字与
  WebClient 401 识别、普通 400/429 不误判。

### [上下文用量] 模型「上下文大小」与对话占用口径不一致（2026-12-23）

- **状态**：✅ 已修复（已提交）
- **现象**：在模型下拉里把模型的「上下文大小」调到 300K/600K 后，对话输入框的上下文圆环分母、
  百分比与压缩/告警仍按模型声明的 1M 计算；切会话时圆环分母还可能回退成会话创建时的旧模型窗口；
  圆环弹层里重复放了一套「上下文长度」下拉，且 token 展示进制与模型徽标不一致（1000 vs 1024）。
- **根因**：`stores/model.js` 的 `contextWindows` 本机覆盖只被模型下拉徽标读取，未参与
  `/api/chat/context-limit`、`/api/sessions/{id}/context-usage` 与对话请求的 `contextLimit` 解析；
  `ContextLimitPreference.resolve` 仍优先读取存量用户级 `context_token_limit`，并把它置于模型窗口之前；
  占用接口按 `session.model`（创建时写入、切换模型不改写）解析分母；后端/圆环的 `formatTokens`/`fmt`
  按 1000 折算，而模型徽标按 1024 折算。
- **修复**：前端新增 `effectiveContextWindow` 统一口径（本机覆盖 > 模型声明，且不超过模型窗口），
  对话请求带上 `contextWindow`，占用接口带当前 `model`/`contextWindow`；后端
  `ContextLimitPreference.resolve/effectiveLimit` 新增覆盖值参数并提高模型窗口优先级，
  存量用户级设置仅在模型未声明窗口时兜底；占用圆环去掉重复的「上下文长度」设置下拉，
  统一按 1024 进制格式化 token；同步更新 `ChatController` 接口说明。
- **防复发**：`ContextLimitPreferenceTest` 改为验证模型窗口优先于旧用户级设置、请求覆盖值优先于
  模型窗口及未声明模型的兜底；前端 `npm run lint`、`npm run test`（111 项）、`npm run build` 通过，
  后端 `mvn -q -o compile -DskipTests` 通过（`SkillPackageServiceTest` 补齐 `assertFalse` 导入后
  `mvn test` 测试编译通过，全量 1339 项中仍有 4 项失败待跟进）。

### [工作区工具] workspace_edit 0 命中只报泛化提示，实测全是模型多抄了 1 个前导空格（2026-12-24）

- **状态**：✅ 已修复（随本次提交）
- **现象**：`workspace_edit` 返回 `操作失败: 未找到要替换的内容。请先 workspace_read 确认实际文本(注意缩进与空白)。`，
  模型往往要重读、重试多次才能改成功。
- **根因**：查库中 9 条真实失败记录并逐字符对照当时的 `workspace_read` 原文，NBSP/零宽/全角空白等特殊符号
  命中 0 条；9 条全部是 `old_string` 行首比实际多 1 个 ASCII 空格。`workspace_read` 的
  `String.format("%6d→ %s", ...)` 在 `→` 后有固定分隔空格，与正文缩进连在一起，模型抄写时容易把分隔空格
  也算进缩进。精确匹配是纯字面子串，一处缩进不一致就 0 命中，而原报错不指出差异位置。
- **修复**：新增 package-private `WorkspaceEditDiagnostics`，0 命中时按“忽略每行首尾空白”再比对一次
  （只诊断、不自动改文件）：唯一候选时给出相似行范围和每行前导/行尾空白差异
  （如“第607行前导空白不一致：你传了 9 个空格，实际 8 个空格”，最多列 6 条）；多候选时给出候选数量与
  前 5 个行号；内容本身不同或纯空白 `old_string` 仍返回原文案。
- **防复发**：`WorkspaceEditDiagnosticsTest` 覆盖前导/行尾空白、Tab 与空格、多候选、内容不同、纯空白
  防死循环、差异条数截断；`WorkspaceFileServiceTest` 补 `edit` 接线测试并断言诊断报错时文件不被修改。

### [产物管理] 产物声明被拖到收尾才做，且声明后删除文件会残留缺失卡（2026-12-24）

- **状态**：✅ 已修复（随本次提交）
- **现象**：模型只在全部任务完成后才调用 `present_files`，中途长时间看不到产物卡；若声明后文件被删或不再交付，没有面向模型的撤回手段，列表里会残留 `exists=false` 的缺失卡。
- **根因**：① `runtime-agent-mode.md` 第 9 条与 `ArtifactPresentTool` 描述都写死"最后一个工具调用必须是 present_files、声明后不要再改文件"，把声明绑死在收尾；② 前端 `useChatStream` 只在流结束时调用 `refreshPanels`，流中 `present_files` 的 `tool_result` 不刷新产物 store；③ 只有用户侧 REST `/artifacts/withdraw`（标 `reverted=true` 留灰卡），模型无法清理自己的声明。
- **修复**：提示词改为"交付文件写完确认即声明，不必等任务结束；后续可继续修改/验证，同路径再声明更新；删除或不再交付用 `present_files` 的 `remove` 移除；收尾前核对补声明"（外置模板与 `RuntimePromptProvider` 兜底同步，顺带修掉兜底缺第 6 条与字面量 `\\n`）；`ArtifactRegistryService.remove` 按 `(sessionId, pathKey)` 物理删除声明行（不校验文件存在、非法路径整批拒绝、幂等）；`ArtifactPresentTool` 增加可选 `remove` 参数（与 `files` 二选一）；前端收到 `present_files` 的 `tool_result` 立即强制刷新产物 store。
- **防复发**：`ArtifactRegistryServiceTest` 补移除声明（文件已删也能删、未匹配/重复/非法路径/不刷新时间）；`ArtifactPresentToolTest` 补 `remove` 分支、二选一与空参数校验；`RuntimePromptProviderTest` 锁定"不必等整个任务结束"与 `remove` 契约。

### [产物预览] HTML 预览读不到同批生成的 JS/CSS/图片（2026-12-24）

- **状态**：✅ 已修复（随本次提交）
- **现象**：模型同批产出的 HTML 在产物面板里打开后样式/脚本全丢；下载或导出 zip 后本地打开正常。
- **根因**：前端用 `<iframe srcdoc="text" sandbox>` 把 HTML 塞进主文档，`srcdoc` 没有可解析相对路径的 URL 基址；且 sandbox 不给 `allow-same-origin`（防读本站 token/DOM），相对路径请求根本无源可发。这是既有安全取舍，不是模型少写了文件。
- **修复**：参考 WorkBuddy 桌面端的「本地静态服务 + 目录令牌」思路，新增工作区预览端点：`GET /api/workspaces/{id}/preview-token?path=` 走登录态与归属校验签发独立类型的短时 JWT（默认 30 分钟，只绑定 workspaceId，不能当 Access Token），返回 `/api/workspaces/{id}/preview/{token}/{path}`；`WorkspacePreviewService` 对每个资源做 `WorkspacePathResolver` READ 校验 + 扩展名白名单 + 单文件上限，流式返回正确 MIME 与预览专用 CSP；安全头过滤器对预览路径豁免全站 CSP/DENY，由控制器给 `X-Frame-Options: SAMEORIGIN`。前端 `ArtifactPreview` 与「新窗口打开」改加载该 URL，iframe 仍保持不带 `allow-same-origin` 的 `sandbox`（opaque origin），新增 `WorkspacePreviewController` / `WorkspacePreviewService` 及 `preview-token-ttl` 配置。
- **防复发**：`WorkspacePreviewServiceTest` 覆盖签发/打开 HTML 与同目录 JS/CSS、扩展名白名单、跨工作区与普通 Access Token 拒绝、过期令牌、路径穿越、中文空格编码与超限 413；`WorkspacePreviewControllerTest` 覆盖 MIME/长度/CSP/正文流与 `%2e%2e` 解码拒绝。

### [工具结果治理] `workspace_read` 读 14199 字符的代码被压成头尾 2000 字符（2026-12-24）

- **状态**：✅ 已修复（随本次提交）
- **现象**：模型读 `app.js`（14199 字符 / 685 行）时只看到头 1400 字符和尾 600 字符，中间函数体全部丢失，随后改代码只能靠猜或重复读。
- **根因**：`AgentOrchestrator` 每轮执行工具前调用 `ToolResultCompressor.allowanceForRound`，把历史工具结果 token 总量与 `window-token-budget: 45000` 比较，触顶后把本轮新结果的单条上限从 `max-length: 20000` 压到 `window-floor-length: 2000`。而默认 `microcompact.strategy=cache-first` 在缓存窗口内不清旧结果，旧结果一直占着预算，导致后面的新读取结果都被压到 2000 字符。与 WorkBuddy 对照：它靠 microcompact 清旧结果、超大结果落盘、auto-compact 摘要旧历史来控上下文，不会因为历史超预算就把当前新工具结果砍到 2k。
- **修复**：对齐 WorkBuddy「清旧不砍新」——① `ToolResultCompressor.microcompact` 检测到回灌窗口工具结果 token 超过 `window-token-budget` 时，即使 cache-first 仍在缓存窗口内也强制清理旧的只读工具结果（最近一轮与 `keep-recent` 仍保留），释放窗口；② 删除 `allowanceForRound` 与 `window-floor-length`：本轮新结果只受单条 `max-length`/`max-token-budget` 约束，不再被历史预算压短，总量兜底交给既有的 `memory.compaction`（按窗口比例摘要，工具循环中段也会复核）；③ `compress` 去掉 maxCharsOverride 重载与 `executeTools` 的 `resultMaxChars` 参数。
- **防复发**：`ToolResultGovernanceTest` 新增 14199 字符结果按 max-length 原样放行回归；`ToolResultCompressorMicrocompactTest` 新增「cache-first 在缓存窗口内遇窗口超预算仍强制清理」；`MicrocompactTest` 改为验证上下文压力下清理旧结果且保留最近一轮。

### [会话侧栏] 选中会话的操作按钮看不清（2026-12-24）

- **状态**：✅ 已修复（随本次提交）
- **现象**：侧栏选中某条会话后，悬停时右侧「重命名 / 导出 / 删除」三个按钮与下方会话标题、预览文字重叠，图标一片模糊。
- **根因**：`ChatSessionSidebar.vue` 的 `.session-actions` 是绝对定位浮层，用渐变底色盖住下面的文字；非选中项悬停时底色是不透明的 `--dcdr-bg-subtle`，而选中项 `.session-item.active .session-actions` 用的是半透明的 `--dcdr-accent-wash`（且叠在同样半透明的选中底上），底下的文字直接从按钮后方透出来；按钮图标本身又用 `--dcdr-text-3` 弱化色，进一步降低可辨识度。
- **修复**：`theme.css` 深、浅两套主题各增一个不透明令牌 `--dcdr-accent-wash-solid`（按各自 `surface` 合成 `accent-wash`，附对比度注释），选中项浮层渐变改用该实色；三个操作按钮默认图标色提到 `--dcdr-text-2`。
- **防复发**：`npm run lint`、`npm run test`（119 项）、`npm run build` 通过；改样式的对比度已写入令牌注释。

### [工具步骤] 流式期间展开编辑步骤提示「没有可定位的变更记录」（2026-12-25）

- **状态**：✅ 已修复（随本次提交）
- **现象**：模型正在流式生成时展开 `workspace_edit` / `workspace_write` 步骤，界面只显示「没有可定位的变更记录，可在下方查看原始结果」，看不到改动 diff 与「撤销这次改动」按钮；刷新或等历史回填后恢复正常。
- **根因**：后端历史接口本身正常（`ToolInvocationEnricher` 能从 tool 消息的 `[workspace-op:...]` 标记回填 `opId`），但 SSE 的 `ChatChunk.toolResult` 只带 `{id, tool, result, sources}`，不带 `opId`；前端 `beginToolStep` / `finishToolStep` 也不保存 `opId`，`streamToolInvocations` 映射时也不带它。`ToolStepItem` 的 `needsDiff = canLoadDiff(seg.name, seg.opId)` 在流式阶段恒为 false，于是必然落到降级提示；流结束时本地消息先以无 `opId` 的快照渲染，也要等异步 `getMessages` 回写才补上。
- **修复**：`ChatChunk` 新增 `opId` 字段与 `withOpId` 链式方法；`AgentOrchestrator` 在 `ToolResultCompressor.compress` 之前按工具名提取 `opId`（`WorkspaceJournal.extractOpId(toolName, result)`，只认写/删工作区工具）并随 `tool_result` 下发，`ToolInvocationEnricher` 复用同一提取口径；前端 `finishToolStep` 把 `chunk.opId` 写入时间线步骤，`streamToolInvocations` 保留 `opId` 以便本地消息立即具备 diff / 撤销所需字段，历史回填继续作兜底。
- **防复发**：`WorkspaceJournalTest` 补按工具名提取（只认 edit/write/delete，read 返回 null）；`frontend/src/utils/toolTrace.test.js` 补历史步骤保留 `opId` 的回归；后端编译 + 相关单测、前端 lint/test/build 验证。

### [对话] 图片上传准备期重复触发发送，同一张图在对话中出现多条提问（2026-12-25）

- **状态**：✅ 已修复（随本次提交）
- **现象**：上传图片后点击发送/按 Enter，对话里出现两条相同内容的 user 消息和同一张图片（不同上传文件、相同 hash），后一条请求把前一条顶掉（日志 `同会话新请求顶替`），前一条没有回答；看起来像"图片分析多轮调用在对话中出现多个"。
- **根因**：`useChatStream.send()` 在 `ensureSession()` 与 `uploadFile()` 的 `await` 期间还没有把 `streaming` 置为 true，也没有清空草稿与 `selectedFiles`；这段准备窗口内再次触发发送会并发进入第二次 `send()`，同一附件被重复上传并各自落一条 user 消息，随后第二次请求在 `ActiveChatRegistry.register` 取消旧请求。LLM 工具轮次只回灌 assistant/tool 消息，不会写入 user 消息，不是模型多轮参数导致的。
- **修复**：`useChatStream` 增加发送准备阶段互斥锁 `sending`（同步占位在第一个 `await` 之前，覆盖建会话与附件上传，拿到流前释放交给 `streaming` 互斥）；`send()` 与 `sendImage()` 均接入。
- **防复发**：`npm run lint`、`npm run test`、`npm run build` 通过；后续新增任何 `await` 前置步骤的发送入口都必须先占同一把锁。

### [产物面板] 切换会话后产物抽屉仍开着（2026-12-25）

- **状态**：✅ 已修复（随本次提交）
- **现象**：在空间会话里打开「产物」面板后切到另一条会话，产物抽屉仍留在屏幕上（模式/视图也沿用上一条会话的）。
- **根因**：`useFileSidebar` 切会话时会自动收起右侧整文件侧栏，但 `stores/artifacts.js` 的 `setSession` 只切换了 sessionId / activeId 并拉新清单，没有收起 `open`；`mode` 也保持上一条会话的 list/preview。
- **修复**：`setSession` 切换会话时把 `open` 置 false、`mode` 重置为 `preview`；各会话的 tab 仍保留在 `allTabs`，切回来点「产物」可继续查看。
- **防复发**：`npm run lint`、`npm run test`、`npm run build` 通过。

### [创作模式] 生成详情弹窗的关闭按钮在浅色主题下看不见（2026-12-25）

- **状态**：✅ 已修复（随本次提交）
- **现象**：创作页点「查看详情」后右上角关闭按钮不可见（悬停也几乎看不出），只能点遮罩关闭。
- **根因**：关闭按钮实际压在右侧信息面板上（不是暗色舞台），但样式写死白字 `#fff` + 10% 白底；浅色主题下 `--dcdr-viewer-panel` 是白色，白字白底完全不可见。
- **修复**：`GenerationDetailDialog.vue` 的 `.viewer-close` 改用 `--dcdr-viewer-btn` / `--dcdr-viewer-line` / `--dcdr-viewer-text` / `--dcdr-viewer-btn-hover` 主题令牌，并补 `type="button"` 与 `aria-label`。
- **防复发**：`npm run lint`、`npm run test`、`npm run build` 通过。

### [创作模式] 查看详情「套用参数」无法回填提示词等数据（2026-12-25）

- **状态**：✅ 已修复（随本次提交）
- **现象**：创作页在生成详情弹窗点「套用参数」，提示词不回填；老记录/失败记录甚至直接提示「该记录没有可套用的参数」。
- **根因**：① 主记录由 `CreativeEngine.buildParamsJson(ImageRequest)` 生成，`paramsJson` 里没有 prompt / size / hasReferImage（只有 n>1 的额外图记录走了 `ImageGenerationWorker` 的全量序列化）；视频待确认/失败记录的 `paramsJson` 也只有 duration / aspectRatio；② 前端 `applyParams` / `applyVideoParams` 只读 `paramsJson`，不回退到记录本身的 `gen.prompt` / `gen.size` / `gen.model` / `gen.referImageUrl`，且图片套用漏了 seed、模型；`params` 为空时直接拦截。
- **修复**：后端 `CreativeEngine` 的图片/视频 `paramsJson` 补齐 prompt / size / model / hasReferImage / hasEndImage / negativePrompt / seed；前端 `CreativeView` 的 `applyParams` / `applyVideoParams` 改为 `paramsJson` 优先、`gen` 字段兜底，补上图片 seed 与模型回填，并在无可回填项时才提示。历史存量记录无需迁移即可套用。
- **防复发**：前端 `npm run lint`、`npm run test`、`npm run build` 通过；本机未找到 Maven，后端 `CreativeEngine` 改动未跑编译（仅简单字段补齐）。

### [知识库检索] rerank 开启但未配置重排引擎 Key 时，纯向量检索也整体失败（2026-12-25）

- **状态**：✅ 已修复（随本次提交）
- **现象**：知识库检索测试返回 500，Agent 的知识库问答工具反复报「知识库检索失败: No qualifying bean of type 'dev.langchain4j.model.scoring.ScoringModel' available」，所有带知识库的对话都无法检索。
- **根因**：`application.yml` 中 `agent.rag.retrieval.rerank.enabled=true`，但当前环境没有 `DASHSCOPE_API_KEY`，`RagRetrievalConfig` 按条件不注册 `ScoringModel` Bean；`KnowledgeBaseContentRetriever` 构造器用 `@Lazy @Nullable ScoringModel` 注入，Spring 仍创建了懒加载代理，检索走到重排分支时解析代理抛出 `NoSuchBeanDefinitionException`。配置注释写着“Bean 不注册则自动禁用”，实际未自动禁用，纯向量检索被一起拖垮。
- **修复**：`KnowledgeBaseContentRetriever` 改为注入 `ObjectProvider<ScoringModel>`，构造时 `getIfAvailable()` 取不到则 `scoringModel=null`，重排分支自动跳过，检索退回纯向量 + BM25 混合检索；同时将 `application.yml` 的 `rerank.enabled` 改回 `false`，与“随仓默认关闭”的注释一致。
- **防复发**：`mvn -q -o compile -DskipTests` 通过；重启后知识库检索测试命中 4 条片段，产品答疑专家对话成功返回带来源引用的回答。注：全量 `mvn -o test` 仍有 4 个与本次改动无关的既有失败（`PermissionTest`、`SkillDiscoveryTest`、`SkillFormatTest`、`SkillInstallToolTest`）。

### [联网搜索] 自动抓取正文偏多、模型主动抓取无硬上限、结果条数配置不一致（2026-12-26）

- **状态**：✅ 已修复（随本次提交）
- **现象**：一次联网问答可能抓取过多网页正文；模型主动调用 `web_extract` 换不同 URL 即可绕过循环检测，单次请求可抓十几篇；`application.yml` 的 `max-results: 12` 被 `max-results-limit: 10` 钳到 10，与工具 schema / 提示词写的“默认 8”不一致。
- **根因**：`extract-budget-per-round` 默认 6 偏大（正常 1~2 个 query + 1 次重试用不到 6 篇）；`extractBudgetPerRound` 只约束搜索后的自动串联抓取，模型主动发起的 `web_extract` 仅靠提示词与循环检测兜底；默认条数配置与上限、schema 三处口径未对齐。
- **修复**：`extract-budget-per-round` 默认 6→3；`max-results` 12→8（上限仍 10，`ToolsProperties.maxResultsLimit` 默认同步为 10）；新增 `max-extract-per-turn`（默认 6 个 URL，0 = 禁止主动抓取），`AgentOrchestrator` 按 URL 数统计本次请求内模型主动 `web_extract` 的抓取量，超限直接跳过并回灌停止提示；`WebSearchBudget` 新增 `extractUrlsSinceLastUser` / `countUrls`；同步更新 `runtime-web-search.md` 与配置注释。
- **防复发**：`WebSearchBudgetTest` 新增按 URL 数统计、跨 user 边界、单次调用截断、单值/脏参数兼容用例；`mvn -q -o compile -DskipTests` 与相关单测通过。

### [子智能体] 取消只切断模型流导致子任务收尾不执行、运行登记残留（2026-12-28）

- **状态**：✅ 已修复（随本次提交）
- **现象**：并行子智能体取消（`SubagentService.cancel(parent)`）后 `isRunning(parent)` 长时间仍为 true，子任务的 `doFinally` 不执行；多子任务时只取消部分或不清理 active 集合。
- **根因**：`SubagentRun.cancel()` 只 dispose 了在途模型流订阅；该订阅位于 `then(...)` 上游，上游被直接取消不会让下游 `then` 完成，外层 `doFinally` 永远等不到终止信号；且 `active` 原先按父会话只存单个 run，并行时会互相挤掉。
- **修复**：`SubagentRun` 增加 `Sinks.Empty` 取消信号，子循环用 `takeUntilOther(run.cancellation())` 正常收尾；`afterTurn` 入口先检查 `isCancelled()` 标记 `cancelled`；`SubagentService.active` 改为父会话 → run 集合，`cancel` 取消全部、`doFinally` 用 `computeIfPresent` 原子摘除。
- **防复发**：`SubagentServiceTest` 新增并行登记/全部取消用例；`WorkspaceFileLocksTest` 覆盖同 workspace 互斥与跨 workspace 互不阻塞。

### [API 限流] 登录用户 60 req/min 过紧，页面刷新/切会话频繁触发 429（2026-12-29）

- **状态**：✅ 已修复（随本次提交）
- **现象**：本地正常操作或验收时频繁出现 `429 Too Many Requests`，日志集中出现 `限流触发: user:... (60 req/min 超限)`；限流后前端整个界面请求失败。
- **根因**：① 限额 60 req/min 对 SPA 太紧：实测首屏 6 个 `/api`，打开一个空间会话累计约 32 个（空间列表、会话列表、每个 Git 空间各拉 `git/status`、会话各面板）；② 侧栏每个 Git 空间都挂 `GitBranchBadge`，切会话/一轮结束/窗口 focus 时全部一起重拉，一次打开会话就产生 11 个 `git/status`；③ `switchSession()` 与 `watch(currentSessionId)` 重复调用 `loadPendingApprovals`，切视图重复请求 `plan-capability`/`interject-capability`/`context-limit`。空闲时无定时轮询，属于交互请求放大叠加固定窗口限额，不是计数实现缺陷。
- **修复**：`application.yml` 登录用户限额 60→300、IP 限额 120→240，`V3Properties` 默认值同步；`GitBranchBadge` 增加 `active`，侧栏只有当前空间跟随刷新信号重拉，窗口 focus 刷新只刷当前空间且同一空间 15 秒节流（侧栏与输入区徽标共享节流表）；移除 `switchSession()` 重复的 `loadPendingApprovals`；能力开关与 `getContextLimit` 做进程内缓存（失败不缓存、更新 context-limit 时刷新缓存）。
- **防复发**：Playwright 实测打开空间会话的后端 `/api` 请求从约 32 个降到 24 个（`git/status` 11→7、`exec-approvals` 2→1），空闲 8 秒无新增请求；前端 `npm run lint`、`npm run test`（165 通过）通过；后端 `mvn -q -o compile -DskipTests` 通过并重启生效（`target/classes/application.yml` 已为 300/240）。
