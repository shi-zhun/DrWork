# V4.1 BUG 与踩坑记录

> 新版本分卷（2026-12-11 起）。条目模板见根目录 `BUGS.md`。

### [安全审查] 全仓安全审查的一批漏洞集中修复（2026-12-11）

- **状态**：✅ 已修复（未提交，工作区改动）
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

- **状态**：✅ 已修复（未提交，随本次改动）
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
