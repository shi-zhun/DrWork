-- =============================================================================
-- V4.0 对话与工作模式：会话用途 + 空间级命令执行授权
-- 全部为增量 DDL，可重复执行；存量工作会话必须在加列后显式回填。
-- =============================================================================

ALTER TABLE sessions ADD COLUMN IF NOT EXISTS mode VARCHAR(16) NOT NULL DEFAULT 'chat';

-- ADD COLUMN 的 DEFAULT 会把存量行一并写成 chat；绑过工作区的会话必须恢复为 agent，
-- 否则升级后这些会话会突然失去文件能力。重复执行时只处理仍为 chat 的存量行。
UPDATE sessions SET mode = 'agent' WHERE workspace_id IS NOT NULL AND mode = 'chat';

COMMENT ON COLUMN sessions.mode IS
    '会话用途: chat=对话(零文件/零命令) / agent=工作(绑定空间后按档位与开关给能力); 创建后不可改';

-- 命令副作用不可由文件回收区撤回，因此独立于文件档位授权，且升级时默认全部关闭。
ALTER TABLE workspaces ADD COLUMN IF NOT EXISTS exec_enabled BOOLEAN NOT NULL DEFAULT FALSE;

COMMENT ON COLUMN workspaces.exec_enabled IS
    '是否允许模型在该目录内执行命令; 默认关闭。开启要求 access_level 至少为 WRITE —— 命令等效于写权限';

-- 批 2 审批门: 与 exec_enabled 正交的第二个开关(允不允许跑 / 跑之前问不问)。
-- 存量空间本来就没有命令能力, 这一列对它们没有实际影响; 默认 TRUE 让新开的命令一律先问人。
ALTER TABLE workspaces ADD COLUMN IF NOT EXISTS exec_require_approval BOOLEAN NOT NULL DEFAULT TRUE;

COMMENT ON COLUMN workspaces.exec_require_approval IS
    '执行命令前是否需用户确认; 默认 TRUE。关闭后命令直接执行(仍受黑名单/超时/审计约束), 只适合完全信任的目录';

-- =============================================================================
-- 批 2 任务清单: 会话级清单必须活过上下文压缩, 所以落库而不是塞在回复文本里。
-- 覆盖式写入: 每次 delete + insert 全量, 清单最多 20 条。
-- =============================================================================

CREATE TABLE IF NOT EXISTS todo_items (
    id          BIGSERIAL PRIMARY KEY,
    session_id  VARCHAR(64)  NOT NULL,
    item_order  INT          NOT NULL,
    text        VARCHAR(200) NOT NULL,
    status      VARCHAR(16)  NOT NULL,
    updated_at  TIMESTAMP    NOT NULL
);

-- 按会话取清单是唯一查询模式, 单列索引足够
CREATE INDEX IF NOT EXISTS idx_todo_session ON todo_items (session_id);

COMMENT ON TABLE todo_items IS 'V4.0 任务清单: 模型用 todo_write 整体覆盖, 前端渲染进度条';
COMMENT ON COLUMN todo_items.status IS 'pending / in_progress / done';

-- =============================================================================
-- 批 2 命令输出留存: 回灌给模型的只有 8000 字符, 用户三天后查报错原文要更完整的一份。
-- 正文按 max-saved-chars 截断(头 20% + 尾 80%), 保留期默认 30 天。
-- =============================================================================

CREATE TABLE IF NOT EXISTS exec_outputs (
    id           BIGSERIAL PRIMARY KEY,
    session_id   VARCHAR(64)   NOT NULL,
    workspace_id VARCHAR(64),
    command      VARCHAR(2000) NOT NULL,
    exit_code    INT           NOT NULL,
    timed_out    BOOLEAN       NOT NULL DEFAULT FALSE,
    truncated    BOOLEAN       NOT NULL DEFAULT FALSE,
    duration_ms  BIGINT        NOT NULL DEFAULT 0,
    output_text  TEXT,
    created_at   TIMESTAMP     NOT NULL
);

-- 列表按会话 + 时间倒序取, 一条复合索引够用
CREATE INDEX IF NOT EXISTS idx_exec_output_session ON exec_outputs (session_id, created_at DESC);

COMMENT ON TABLE exec_outputs IS 'V4.0 命令输出留存: 会话内可回看、可检索; 过期由清理任务删除';
COMMENT ON COLUMN exec_outputs.output_text IS '截断后的完整输出(头 20% + 尾 80%), 比回灌给模型的更长';

-- =============================================================================
-- 批 3 命令审批 B 形态: 挂起落库 → SSE 主动结束 → 用户允许后从落库点续跑。
-- 为什么必须落库: A 形态只能在同一个 SSE 里等答复, 而网关/浏览器 60s 级断流, "10 分钟后再点允许"
-- 是常态。落表之后"挂起"是状态而不是连接, 重启、刷新、换设备都能继续。
--
-- 状态机: pending → approved / denied → consumed; 执行被拒或失败落 failed。
-- 同一行只能被消费一次: 恢复前先做条件更新(status = 'pending'), 并发双击只有一个赢家。
-- =============================================================================

CREATE TABLE IF NOT EXISTS exec_approval_requests (
    id               BIGSERIAL PRIMARY KEY,
    session_id       VARCHAR(64)   NOT NULL,
    workspace_id     VARCHAR(64)   NOT NULL,
    tool_call_id     VARCHAR(64)   NOT NULL,
    command          VARCHAR(2000) NOT NULL,
    cwd              VARCHAR(1024) NOT NULL,
    command_hash     VARCHAR(32)   NOT NULL,
    timeout_seconds  INT           NOT NULL DEFAULT 60,
    status           VARCHAR(16)   NOT NULL,
    created_at       TIMESTAMP     NOT NULL,
    decided_at       TIMESTAMP,
    decided_by       VARCHAR(64),
    resume_round     INT,
    error            VARCHAR(1024)
);

-- 两个查询模式: "会话内待确认列表" 与 "按会话 + 工具调用找那一行"
CREATE INDEX IF NOT EXISTS idx_exec_approval_session_status ON exec_approval_requests (session_id, status);
CREATE INDEX IF NOT EXISTS idx_exec_approval_tool_call ON exec_approval_requests (session_id, tool_call_id);

COMMENT ON TABLE exec_approval_requests IS
    'V4.0 批 3 挂起中的命令审批: 存命令原文与 cwd, 恢复时按它们执行(不接受前端传入命令文本)';
COMMENT ON COLUMN exec_approval_requests.command_hash IS
    'sha256(命令原文 + cwd) 前 16 位; 恢复前重算比对, 库被改过就拒绝恢复';
COMMENT ON COLUMN exec_approval_requests.status IS
    'pending / approved / denied / consumed / failed; consumed = 决定已落地, 不可能再被执行一次';
COMMENT ON COLUMN exec_approval_requests.resume_round IS
    '留痕: 挂起发生在第几轮工具调用。恢复锚点是 (session_id, tool_call_id), 不依赖本列';

-- =============================================================================
-- 批 3 Plan 模式: planned(只出计划) → approved(按计划执行)。
-- 为什么不是 mode='plan': 批 1 的不变量是「会话用途创建后不可改」, 而确认计划后必须立刻能干活动手。
-- 计划态是 agent 会话的一个阶段, 不是第二种用途 —— 落地偏差已写进 docs/24 表 2 下方。
-- =============================================================================

ALTER TABLE sessions ADD COLUMN IF NOT EXISTS plan_state VARCHAR(16) NOT NULL DEFAULT 'none';

COMMENT ON COLUMN sessions.plan_state IS
    '计划态: none=未开计划 / planned=只出计划待确认(写/删/命令一律拒绝) / approved=已确认, 按计划执行';

ALTER TABLE sessions ADD COLUMN IF NOT EXISTS plan_text TEXT;

COMMENT ON COLUMN sessions.plan_text IS
    '用户确认过的计划正文(快照)。存快照而不是每轮读 todo_items: 清单会被执行过程改写, 必须固定"确认的是哪一版"';

-- =============================================================================
-- V4.1 对话消息完整性: 同一会话内 seq 必须唯一。
-- 为什么: seq 是"会话内序号", 截断历史靠 seq >= fromSeq, 重新生成靠 max(seq)+1。
-- 一旦同 seq 出现两行(并发写 / 删除静默失效后重写), 历史顺序与截断位置都会失真,
-- 而这种错位在接口测试里看不出来 —— 加唯一索引让它在写入那一刻就失败。
--
-- 上线顺序(重要): 先清存量重复, 再建索引, 否则建索引会直接失败。
--   查重:
--     SELECT session_id, seq, count(*) FROM messages
--      GROUP BY session_id, seq HAVING count(*) > 1;
--   清理(先备份, 保留 id 最小的一行):
--     CREATE TABLE IF NOT EXISTS messages_dup_backup AS
--       SELECT m.* FROM messages m
--        WHERE EXISTS (SELECT 1 FROM messages x
--                       WHERE x.session_id = m.session_id AND x.seq = m.seq AND x.id < m.id);
--     DELETE FROM messages m
--      WHERE EXISTS (SELECT 1 FROM messages x
--                     WHERE x.session_id = m.session_id AND x.seq = m.seq AND x.id < m.id);
-- 空回答(正文为空的 assistant)建议同批清掉, 它们是同一个问题的另一半:
--   SELECT session_id, seq FROM messages
--    WHERE role = 'assistant' AND coalesce(content, '') = '';
-- =============================================================================

CREATE UNIQUE INDEX IF NOT EXISTS uq_messages_session_seq ON messages(session_id, seq);

-- =============================================================================
-- 用户自定义模型的思考档位声明 (V4.0)
--   NULL   = 自动: 按 base-url 识别厂商口径(DashScope/OpenAI/DeepSeek 有档位, 其余为空)
--   'none' = 用户明确声明该模型不能调档(前端强度条置灰)
--   其余   = 逗号分隔的档位名, 如 'low,medium,xhigh'
-- 加列用 IF NOT EXISTS 保证脚本可重复执行; ddl-auto=update 也能补列, 但补不出 COMMENT。
-- =============================================================================
ALTER TABLE user_model_configs ADD COLUMN IF NOT EXISTS thinking_efforts VARCHAR(128);
COMMENT ON COLUMN user_model_configs.thinking_efforts IS '思考档位声明: NULL=按端点自动, none=不支持, 其余为逗号分隔档位名';
-- 思考方言: 中转/聚合网关域名不在内置识别名单时由用户显式选择(如 deepseek); NULL=按 base-url 自动识别
ALTER TABLE user_model_configs ADD COLUMN IF NOT EXISTS thinking_dialect VARCHAR(32);
COMMENT ON COLUMN user_model_configs.thinking_dialect IS '思考方言: NULL=按 base-url 自动识别; deepseek/dashscope/openai/moonshot/ark/zhipu/minimax/hunyuan/none';

-- =============================================================================
-- 用户自定义模型类型 (V4.0)
--   CHAT  = 对话模型(OpenAI 兼容 /chat/completions), 存量数据的默认值
--   IMAGE = 图片模型(OpenAI 兼容 /images/generations)
--   VIDEO = 视频模型(kling / wan 协议, 见 provider 列)
-- i2v_model 仅 VIDEO + wan 有意义: 万相 t2v/i2v 是两个模型名, 不能靠改字符串推导; 空则沿用 model。
-- =============================================================================
ALTER TABLE user_model_configs ADD COLUMN IF NOT EXISTS model_type VARCHAR(16) NOT NULL DEFAULT 'CHAT';
COMMENT ON COLUMN user_model_configs.model_type IS '模型类型: CHAT=对话, IMAGE=图片, VIDEO=视频';
ALTER TABLE user_model_configs ADD COLUMN IF NOT EXISTS i2v_model VARCHAR(128);
COMMENT ON COLUMN user_model_configs.i2v_model IS '图生视频模型名(仅 wan 视频协议, 空则沿用 model)';

-- =============================================================================
-- 知识库默认向量化模型对齐 (V4.0)
-- 建表脚本(v2.0)里的默认值曾是 text-embedding-v3, 但 v3 不支持 1536 维,
-- 与 document_chunks.embedding VECTOR(1536) 及 application.yml 的 text-embedding-v4 冲突。
-- 只改列默认值, 不动存量行: 存量知识库的 embedding_model 由业务按需迁移。
-- ALTER COLUMN ... SET DEFAULT 可重复执行。
-- =============================================================================
ALTER TABLE knowledge_bases ALTER COLUMN embedding_model SET DEFAULT 'text-embedding-v4';

-- =============================================================================
-- Agent 产物声明 (V4.0 产物落盘)
--   一行 = 某会话把某文件显式声明为交付物; 文件内容仍在工作区原位, 不复制。
--   与 journal (改了什么) 是两条链路: 产物列表只读这张表, 改动面板只读 journal。
--   path_key 是归一化后的相对路径(反斜杠转 /、消解 .、去前导 ./、折叠重复分隔符),
--   用于同会话去重; 大小写保留 —— Windows 上 A.md 与 a.md 视为两条, 这是已知限制。
--   first_declared_at 与 updated_at 分开: 前者首次声明后不变, 后者重声明即刷新,
--   排序与时间窗口都用 updated_at (对外字段 declaredAt / createdAt)。
-- =============================================================================
CREATE TABLE IF NOT EXISTS workspace_artifacts (
    id                VARCHAR(64)  PRIMARY KEY,
    workspace_id      VARCHAR(64)  NOT NULL,
    session_id        VARCHAR(64)  NOT NULL,
    path              VARCHAR(512) NOT NULL,
    path_key          VARCHAR(512) NOT NULL,
    name              VARCHAR(255) NOT NULL,
    bytes             BIGINT       NOT NULL DEFAULT 0,
    source            VARCHAR(32)  NOT NULL DEFAULT 'present_files',
    explanation       VARCHAR(512),
    reverted          BOOLEAN      NOT NULL DEFAULT false,
    first_declared_at TIMESTAMP    NOT NULL,
    updated_at        TIMESTAMP    NOT NULL
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_workspace_artifact_path
    ON workspace_artifacts (session_id, path_key);
CREATE INDEX IF NOT EXISTS idx_workspace_artifact_ws_time
    ON workspace_artifacts (workspace_id, updated_at);
CREATE INDEX IF NOT EXISTS idx_workspace_artifact_session_time
    ON workspace_artifacts (session_id, updated_at);

COMMENT ON TABLE  workspace_artifacts                   IS 'Agent 显式声明的交付物; 文件内容仍在工作区原位';
COMMENT ON COLUMN workspace_artifacts.workspace_id      IS '冗余的空间归属, 供跨会话聚合少一次 join';
COMMENT ON COLUMN workspace_artifacts.path              IS '模型声明的相对路径(清洗后), 重复声明不改写';
COMMENT ON COLUMN workspace_artifacts.path_key          IS '归一化相对路径, 唯一键的一部分; 大小写保留';
COMMENT ON COLUMN workspace_artifacts.source            IS '来源; 本期恒为 present_files';
COMMENT ON COLUMN workspace_artifacts.reverted          IS '声明是否被用户撤回, 与磁盘文件是否存在无关';
COMMENT ON COLUMN workspace_artifacts.first_declared_at IS '首次声明时间, 写入后不变';
COMMENT ON COLUMN workspace_artifacts.updated_at        IS '最近一次声明时间; 排序与窗口过滤用';

-- =============================================================================
-- 安全加固: Token 版本与 Access Token 作废边界落库(2026-12 安全审查产出)
-- token_version: 登出/改密/禁用/降级/重置密码时递增, 旧版本 Refresh Token 立即失效(存量 NULL 按 1)。
-- access_token_revocations: 按用户一条作废边界, 纯内存黑名单重启会清空导致已登出 Token 复活,
-- 故落库为真值源(进程内缓存仅为免查库)。实体: UserEntity.tokenVersion / AccessTokenRevocationEntity。
-- =============================================================================

ALTER TABLE users ADD COLUMN IF NOT EXISTS token_version INTEGER;
COMMENT ON COLUMN users.token_version IS
    'Refresh Token 版本号; 登出/改密/禁用/降级/重置密码时递增使旧刷新凭证整体失效; NULL 按 1';

CREATE TABLE IF NOT EXISTS access_token_revocations (
    user_id           VARCHAR(64) PRIMARY KEY,
    revoked_since_ms  BIGINT NOT NULL
);
COMMENT ON TABLE access_token_revocations IS
    'Access Token 作废边界(按用户): 此刻之前签发的 Access Token 一律失效; 落库防重启复活';

-- =============================================================================
-- 模型逻辑主键迁移: 展示名 name -> 上游 model id (V4.0, 2026-12)
--   背景: 内置模型的 name 只做展示, 逻辑关联统一改用 model(内置只收官方端点, 同类型下同名即同一模型)。
--   本脚本把存量数据里按旧 name 保存的模型标识批量改成新的 model 主键; 自定义模型是 custom:<uuid>, 不在迁移范围。
--   可重复执行: 每条 UPDATE 都带旧值条件, 已迁移的行不会被二次改动。
--   映射以本仓库 agent-models.yml 为准; 若部署方改过 model 值, 需按自己的配置调整下面映射。
-- =============================================================================

-- 对话模型
UPDATE sessions SET model = 'glm-5.3' WHERE model = 'zhipu-chat';
UPDATE sessions SET model = 'glm-5.3-flash' WHERE model = 'zhipu-flash-chat';
UPDATE sessions SET model = 'glm-5v-turbo' WHERE model = 'zhipu-vision-chat';
UPDATE sessions SET model = 'qwen3.8-flash' WHERE model = 'qwen-chat';
UPDATE sessions SET model = 'qwen4-max' WHERE model = 'qwen-max-chat';
UPDATE sessions SET model = 'DeepSeek-V4.1-Flash' WHERE model = 'deepseek-chat';
UPDATE sessions SET model = 'deepseek-v4-pro' WHERE model = 'deepseek-pro-chat';
UPDATE sessions SET model = 'kimi-k3' WHERE model = 'kimi-chat';
UPDATE sessions SET model = 'doubao-seed-evolving' WHERE model = 'doubao-chat';
UPDATE sessions SET model = 'ernie-5.1' WHERE model = 'ernie-chat';
UPDATE sessions SET model = 'hy4' WHERE model = 'hunyuan-chat';
UPDATE sessions SET model = 'hy4-flash' WHERE model = 'hunyuan-lite-chat';
UPDATE sessions SET model = 'MiniMax-M3.1-Flash' WHERE model = 'minimax-chat';
UPDATE sessions SET model = 'MiniMax-M2.7' WHERE model = 'minimax-lite-chat';
UPDATE sessions SET model = 'qwen3:8b' WHERE model = 'ollama-chat';
-- 创作模型
UPDATE sessions SET model = 'qwen-image-2.0-pro-2026-06-22' WHERE model = 'qwen-image';
UPDATE sessions SET model = 'cogview-3' WHERE model = 'zhipu-image';
UPDATE sessions SET model = 'kling-v1' WHERE model = 'kling-video';
UPDATE sessions SET model = 'wan2.7-t2v-2026-06-12' WHERE model = 'wan-video';
UPDATE sessions SET model = 'sambert-zhide-v1' WHERE model = 'qwen-audio';

UPDATE messages SET model = 'glm-5.3' WHERE model = 'zhipu-chat';
UPDATE messages SET model = 'glm-5.3-flash' WHERE model = 'zhipu-flash-chat';
UPDATE messages SET model = 'glm-5v-turbo' WHERE model = 'zhipu-vision-chat';
UPDATE messages SET model = 'qwen3.8-flash' WHERE model = 'qwen-chat';
UPDATE messages SET model = 'qwen4-max' WHERE model = 'qwen-max-chat';
UPDATE messages SET model = 'DeepSeek-V4.1-Flash' WHERE model = 'deepseek-chat';
UPDATE messages SET model = 'deepseek-v4-pro' WHERE model = 'deepseek-pro-chat';
UPDATE messages SET model = 'kimi-k3' WHERE model = 'kimi-chat';
UPDATE messages SET model = 'doubao-seed-evolving' WHERE model = 'doubao-chat';
UPDATE messages SET model = 'ernie-5.1' WHERE model = 'ernie-chat';
UPDATE messages SET model = 'hy4' WHERE model = 'hunyuan-chat';
UPDATE messages SET model = 'hy4-flash' WHERE model = 'hunyuan-lite-chat';
UPDATE messages SET model = 'MiniMax-M3.1-Flash' WHERE model = 'minimax-chat';
UPDATE messages SET model = 'MiniMax-M2.7' WHERE model = 'minimax-lite-chat';
UPDATE messages SET model = 'qwen3:8b' WHERE model = 'ollama-chat';

UPDATE messages SET vision_model = 'glm-5.3' WHERE vision_model = 'zhipu-chat';
UPDATE messages SET vision_model = 'glm-5.3-flash' WHERE vision_model = 'zhipu-flash-chat';
UPDATE messages SET vision_model = 'glm-5v-turbo' WHERE vision_model = 'zhipu-vision-chat';
UPDATE messages SET vision_model = 'qwen3.8-flash' WHERE vision_model = 'qwen-chat';
UPDATE messages SET vision_model = 'qwen4-max' WHERE vision_model = 'qwen-max-chat';
UPDATE messages SET vision_model = 'DeepSeek-V4.1-Flash' WHERE vision_model IN ('deepseek-chat', 'deepseek-chat-flash-1214');
UPDATE messages SET vision_model = 'deepseek-v4-pro' WHERE vision_model = 'deepseek-pro-chat';
UPDATE messages SET vision_model = 'kimi-k3' WHERE vision_model = 'kimi-chat';
UPDATE messages SET vision_model = 'doubao-seed-evolving' WHERE vision_model = 'doubao-chat';
UPDATE messages SET vision_model = 'ernie-5.1' WHERE vision_model = 'ernie-chat';
UPDATE messages SET vision_model = 'hy4' WHERE vision_model = 'hunyuan-chat';
UPDATE messages SET vision_model = 'hy4-flash' WHERE vision_model = 'hunyuan-lite-chat';
UPDATE messages SET vision_model = 'MiniMax-M3.1-Flash' WHERE vision_model = 'minimax-chat';
UPDATE messages SET vision_model = 'MiniMax-M2.7' WHERE vision_model = 'minimax-lite-chat';
UPDATE messages SET vision_model = 'qwen3:8b' WHERE vision_model = 'ollama-chat';

UPDATE agent_definitions SET model = 'glm-5.3' WHERE model = 'zhipu-chat';
UPDATE agent_definitions SET model = 'glm-5.3-flash' WHERE model = 'zhipu-flash-chat';
UPDATE agent_definitions SET model = 'glm-5v-turbo' WHERE model = 'zhipu-vision-chat';
UPDATE agent_definitions SET model = 'qwen3.8-flash' WHERE model = 'qwen-chat';
UPDATE agent_definitions SET model = 'qwen4-max' WHERE model = 'qwen-max-chat';
UPDATE agent_definitions SET model = 'DeepSeek-V4.1-Flash' WHERE model = 'deepseek-chat';
UPDATE agent_definitions SET model = 'deepseek-v4-pro' WHERE model = 'deepseek-pro-chat';
UPDATE agent_definitions SET model = 'kimi-k3' WHERE model = 'kimi-chat';
UPDATE agent_definitions SET model = 'doubao-seed-evolving' WHERE model = 'doubao-chat';
UPDATE agent_definitions SET model = 'ernie-5.1' WHERE model = 'ernie-chat';
UPDATE agent_definitions SET model = 'hy4' WHERE model = 'hunyuan-chat';
UPDATE agent_definitions SET model = 'hy4-flash' WHERE model = 'hunyuan-lite-chat';
UPDATE agent_definitions SET model = 'MiniMax-M3.1-Flash' WHERE model = 'minimax-chat';
UPDATE agent_definitions SET model = 'MiniMax-M2.7' WHERE model = 'minimax-lite-chat';
UPDATE agent_definitions SET model = 'qwen3:8b' WHERE model = 'ollama-chat';

UPDATE agent_definition_versions SET model = 'glm-5.3' WHERE model = 'zhipu-chat';
UPDATE agent_definition_versions SET model = 'glm-5.3-flash' WHERE model = 'zhipu-flash-chat';
UPDATE agent_definition_versions SET model = 'glm-5v-turbo' WHERE model = 'zhipu-vision-chat';
UPDATE agent_definition_versions SET model = 'qwen3.8-flash' WHERE model = 'qwen-chat';
UPDATE agent_definition_versions SET model = 'qwen4-max' WHERE model = 'qwen-max-chat';
UPDATE agent_definition_versions SET model = 'DeepSeek-V4.1-Flash' WHERE model = 'deepseek-chat';
UPDATE agent_definition_versions SET model = 'deepseek-v4-pro' WHERE model = 'deepseek-pro-chat';
UPDATE agent_definition_versions SET model = 'kimi-k3' WHERE model = 'kimi-chat';
UPDATE agent_definition_versions SET model = 'doubao-seed-evolving' WHERE model = 'doubao-chat';
UPDATE agent_definition_versions SET model = 'ernie-5.1' WHERE model = 'ernie-chat';
UPDATE agent_definition_versions SET model = 'hy4' WHERE model = 'hunyuan-chat';
UPDATE agent_definition_versions SET model = 'hy4-flash' WHERE model = 'hunyuan-lite-chat';
UPDATE agent_definition_versions SET model = 'MiniMax-M3.1-Flash' WHERE model = 'minimax-chat';
UPDATE agent_definition_versions SET model = 'MiniMax-M2.7' WHERE model = 'minimax-lite-chat';
UPDATE agent_definition_versions SET model = 'qwen3:8b' WHERE model = 'ollama-chat';

UPDATE scheduled_tasks SET model = 'glm-5.3' WHERE model = 'zhipu-chat';
UPDATE scheduled_tasks SET model = 'glm-5.3-flash' WHERE model = 'zhipu-flash-chat';
UPDATE scheduled_tasks SET model = 'glm-5v-turbo' WHERE model = 'zhipu-vision-chat';
UPDATE scheduled_tasks SET model = 'qwen3.8-flash' WHERE model = 'qwen-chat';
UPDATE scheduled_tasks SET model = 'qwen4-max' WHERE model = 'qwen-max-chat';
UPDATE scheduled_tasks SET model = 'DeepSeek-V4.1-Flash' WHERE model = 'deepseek-chat';
UPDATE scheduled_tasks SET model = 'deepseek-v4-pro' WHERE model = 'deepseek-pro-chat';
UPDATE scheduled_tasks SET model = 'kimi-k3' WHERE model = 'kimi-chat';
UPDATE scheduled_tasks SET model = 'doubao-seed-evolving' WHERE model = 'doubao-chat';
UPDATE scheduled_tasks SET model = 'ernie-5.1' WHERE model = 'ernie-chat';
UPDATE scheduled_tasks SET model = 'hy4' WHERE model = 'hunyuan-chat';
UPDATE scheduled_tasks SET model = 'hy4-flash' WHERE model = 'hunyuan-lite-chat';
UPDATE scheduled_tasks SET model = 'MiniMax-M3.1-Flash' WHERE model = 'minimax-chat';
UPDATE scheduled_tasks SET model = 'MiniMax-M2.7' WHERE model = 'minimax-lite-chat';
UPDATE scheduled_tasks SET model = 'qwen3:8b' WHERE model = 'ollama-chat';

UPDATE context_compactions SET model = 'glm-5.3' WHERE model = 'zhipu-chat';
UPDATE context_compactions SET model = 'glm-5.3-flash' WHERE model = 'zhipu-flash-chat';
UPDATE context_compactions SET model = 'glm-5v-turbo' WHERE model = 'zhipu-vision-chat';
UPDATE context_compactions SET model = 'qwen3.8-flash' WHERE model = 'qwen-chat';
UPDATE context_compactions SET model = 'qwen4-max' WHERE model = 'qwen-max-chat';
UPDATE context_compactions SET model = 'DeepSeek-V4.1-Flash' WHERE model = 'deepseek-chat';
UPDATE context_compactions SET model = 'deepseek-v4-pro' WHERE model = 'deepseek-pro-chat';
UPDATE context_compactions SET model = 'kimi-k3' WHERE model = 'kimi-chat';
UPDATE context_compactions SET model = 'doubao-seed-evolving' WHERE model = 'doubao-chat';
UPDATE context_compactions SET model = 'ernie-5.1' WHERE model = 'ernie-chat';
UPDATE context_compactions SET model = 'hy4' WHERE model = 'hunyuan-chat';
UPDATE context_compactions SET model = 'hy4-flash' WHERE model = 'hunyuan-lite-chat';
UPDATE context_compactions SET model = 'MiniMax-M3.1-Flash' WHERE model = 'minimax-chat';
UPDATE context_compactions SET model = 'MiniMax-M2.7' WHERE model = 'minimax-lite-chat';
UPDATE context_compactions SET model = 'qwen3:8b' WHERE model = 'ollama-chat';

UPDATE message_feedback SET model = 'glm-5.3' WHERE model = 'zhipu-chat';
UPDATE message_feedback SET model = 'glm-5.3-flash' WHERE model = 'zhipu-flash-chat';
UPDATE message_feedback SET model = 'glm-5v-turbo' WHERE model = 'zhipu-vision-chat';
UPDATE message_feedback SET model = 'qwen3.8-flash' WHERE model = 'qwen-chat';
UPDATE message_feedback SET model = 'qwen4-max' WHERE model = 'qwen-max-chat';
UPDATE message_feedback SET model = 'DeepSeek-V4.1-Flash' WHERE model = 'deepseek-chat';
UPDATE message_feedback SET model = 'deepseek-v4-pro' WHERE model = 'deepseek-pro-chat';
UPDATE message_feedback SET model = 'kimi-k3' WHERE model = 'kimi-chat';
UPDATE message_feedback SET model = 'doubao-seed-evolving' WHERE model = 'doubao-chat';
UPDATE message_feedback SET model = 'ernie-5.1' WHERE model = 'ernie-chat';
UPDATE message_feedback SET model = 'hy4' WHERE model = 'hunyuan-chat';
UPDATE message_feedback SET model = 'hy4-flash' WHERE model = 'hunyuan-lite-chat';
UPDATE message_feedback SET model = 'MiniMax-M3.1-Flash' WHERE model = 'minimax-chat';
UPDATE message_feedback SET model = 'MiniMax-M2.7' WHERE model = 'minimax-lite-chat';
UPDATE message_feedback SET model = 'qwen3:8b' WHERE model = 'ollama-chat';

UPDATE llm_usage_logs SET model = 'glm-5.3' WHERE model = 'zhipu-chat';
UPDATE llm_usage_logs SET model = 'glm-5.3-flash' WHERE model = 'zhipu-flash-chat';
UPDATE llm_usage_logs SET model = 'glm-5v-turbo' WHERE model = 'zhipu-vision-chat';
UPDATE llm_usage_logs SET model = 'qwen3.8-flash' WHERE model = 'qwen-chat';
UPDATE llm_usage_logs SET model = 'qwen4-max' WHERE model = 'qwen-max-chat';
UPDATE llm_usage_logs SET model = 'DeepSeek-V4.1-Flash' WHERE model = 'deepseek-chat';
UPDATE llm_usage_logs SET model = 'deepseek-v4-pro' WHERE model = 'deepseek-pro-chat';
UPDATE llm_usage_logs SET model = 'kimi-k3' WHERE model = 'kimi-chat';
UPDATE llm_usage_logs SET model = 'doubao-seed-evolving' WHERE model = 'doubao-chat';
UPDATE llm_usage_logs SET model = 'ernie-5.1' WHERE model = 'ernie-chat';
UPDATE llm_usage_logs SET model = 'hy4' WHERE model = 'hunyuan-chat';
UPDATE llm_usage_logs SET model = 'hy4-flash' WHERE model = 'hunyuan-lite-chat';
UPDATE llm_usage_logs SET model = 'MiniMax-M3.1-Flash' WHERE model = 'minimax-chat';
UPDATE llm_usage_logs SET model = 'MiniMax-M2.7' WHERE model = 'minimax-lite-chat';
UPDATE llm_usage_logs SET model = 'qwen3:8b' WHERE model = 'ollama-chat';

UPDATE projects SET default_model = 'qwen-image-2.0-pro-2026-06-22' WHERE default_model = 'qwen-image';
UPDATE projects SET default_model = 'cogview-3' WHERE default_model = 'zhipu-image';
UPDATE projects SET default_model = 'kling-v1' WHERE default_model = 'kling-video';
UPDATE projects SET default_model = 'wan2.7-t2v-2026-06-12' WHERE default_model = 'wan-video';
UPDATE projects SET default_model = 'sambert-zhide-v1' WHERE default_model = 'qwen-audio';

UPDATE generations SET model = 'qwen-image-2.0-pro-2026-06-22' WHERE model = 'qwen-image';
UPDATE generations SET model = 'cogview-3' WHERE model = 'zhipu-image';
UPDATE generations SET model = 'kling-v1' WHERE model = 'kling-video';
UPDATE generations SET model = 'wan2.7-t2v-2026-06-12' WHERE model = 'wan-video';
UPDATE generations SET model = 'sambert-zhide-v1' WHERE model = 'qwen-audio';

-- =============================================================================
-- 创作项目包导出/导入: 视频尾帧参考图也需要落库, 才能随项目包一起导出与还原。
-- 旧记录该列为 NULL(历史上只记录了 hasEndImage 标记, 未保存尾帧图片)。
-- =============================================================================
ALTER TABLE generations ADD COLUMN IF NOT EXISTS end_image_url VARCHAR(1024);
COMMENT ON COLUMN generations.end_image_url IS '视频尾帧参考图路径(首尾帧模式), 项目包导出/导入时随记录迁移';


-- =============================================================================
-- V4.1 技能重构: 技能改为 SKILL.md 目录包(文件为运行时真相), 旧 DB 表不再使用。
-- 用户已明确旧数据不需要迁移、可以删除。DROP 幂等, 可重复执行。
-- 注意: 本段不会由 ddl-auto=update 自动执行(它只补表/列、不删表), 升级已有库需手工执行本脚本;
--       全新部署时本段随 07_ 脚本自动执行, 删掉空表无副作用。
-- =============================================================================
DROP TABLE IF EXISTS skill_definitions;

-- =============================================================================
-- V4.1 Token 消耗明细: 每条回答的输入/输出/缓存/思考拆分 + 逐次模型调用明细
-- 存 JSON(结构见 TokenDetail); 老消息为 NULL, 界面降级为只显示总计。
-- =============================================================================
ALTER TABLE messages ADD COLUMN IF NOT EXISTS token_detail_json TEXT;
COMMENT ON COLUMN messages.token_detail_json IS '本轮回答的 Token 消耗明细(JSON: input/output/cache/reasoning + calls)';

-- =============================================================================
-- V4.2 分支开发模式: Worktree 任务隔离
-- 内部空间记录（parent_workspace_id 非空，不对外列出）承载 worktree 根目录；
-- session_worktrees 保存任务分支/基础分支/路径等元数据（删会话保留记录供清理模块处理）。
-- =============================================================================
ALTER TABLE workspaces ADD COLUMN IF NOT EXISTS parent_workspace_id VARCHAR(64);
COMMENT ON COLUMN workspaces.parent_workspace_id IS '父空间 ID(V4.2): 非空表示 Worktree 任务内部空间，不对外列出';
CREATE INDEX IF NOT EXISTS idx_workspace_parent ON workspaces(parent_workspace_id);

CREATE TABLE IF NOT EXISTS session_worktrees (
    id                      VARCHAR(64)   PRIMARY KEY,
    session_id              VARCHAR(64)   NOT NULL,
    parent_workspace_id     VARCHAR(64)   NOT NULL,
    worktree_workspace_id   VARCHAR(64)   NOT NULL,
    path                    VARCHAR(1024) NOT NULL,
    branch                  VARCHAR(255)  NOT NULL,
    base_type               VARCHAR(16)   NOT NULL,
    base_remote             VARCHAR(128),
    base_branch             VARCHAR(255)  NOT NULL,
    base_commit             VARCHAR(64)   NOT NULL,
    created_at              TIMESTAMP     NOT NULL DEFAULT now(),
    updated_at              TIMESTAMP     NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_session_worktree_session ON session_worktrees(session_id);
CREATE UNIQUE INDEX IF NOT EXISTS uk_session_worktree_workspace ON session_worktrees(worktree_workspace_id);
CREATE INDEX IF NOT EXISTS idx_session_worktree_parent ON session_worktrees(parent_workspace_id);
COMMENT ON TABLE session_worktrees IS 'Worktree 任务元数据(V4.2): 任务分支/基础分支/工作目录路径';
COMMENT ON COLUMN session_worktrees.session_id IS '所属会话 ID; 会话删除后记录保留供清理';
COMMENT ON COLUMN session_worktrees.parent_workspace_id IS '父空间(用户原选空间) ID';
COMMENT ON COLUMN session_worktrees.worktree_workspace_id IS '内部空间记录 ID(会话 workspaceId 指向它)';
COMMENT ON COLUMN session_worktrees.path IS 'worktree 绝对路径(应用数据目录下)';
COMMENT ON COLUMN session_worktrees.branch IS '任务分支名 drwork/<base>-<8hex>';
COMMENT ON COLUMN session_worktrees.base_type IS '基础分支类型 local/remote';
COMMENT ON COLUMN session_worktrees.base_remote IS '基础分支远程名(base_type=remote 时)';
COMMENT ON COLUMN session_worktrees.base_branch IS '基础分支短名';
COMMENT ON COLUMN session_worktrees.base_commit IS '创建时解析的基础分支 commit SHA';

-- =============================================================================
-- V4.2 worktree-finish: 收尾状态（active 进行中 / merged 已合并 / cleaned 已清理）
-- 老记录由默认值回填为 active；cleaned 保留会话/内部空间/元数据，只删除 worktree 目录与任务分支。
-- =============================================================================
ALTER TABLE session_worktrees ADD COLUMN IF NOT EXISTS status VARCHAR(16) NOT NULL DEFAULT 'active';
ALTER TABLE session_worktrees ADD COLUMN IF NOT EXISTS merged_at TIMESTAMP;
ALTER TABLE session_worktrees ADD COLUMN IF NOT EXISTS cleaned_at TIMESTAMP;
COMMENT ON COLUMN session_worktrees.status IS '任务状态(V4.2): active 进行中 / merged 已合并 / cleaned 已清理';

-- =============================================================================
-- V4.1 多 Agent 展示：子智能体执行记录与只读子对话转录
-- 子任务内部消息不写入父会话 messages（保持上下文隔离），按 runId 单独保存 JSON 转录；
-- 随父会话删除级联清理（SessionCleanupService）。
-- =============================================================================
CREATE TABLE IF NOT EXISTS subagent_runs (
    id                VARCHAR(64)  PRIMARY KEY,
    parent_session_id VARCHAR(64)  NOT NULL,
    task_call_id      VARCHAR(128),
    description       VARCHAR(512),
    prompt            TEXT,
    status            VARCHAR(16)  NOT NULL DEFAULT 'done',
    model             VARCHAR(128),
    rounds            INTEGER      NOT NULL DEFAULT 0,
    tool_calls        INTEGER      NOT NULL DEFAULT 0,
    tokens            BIGINT       NOT NULL DEFAULT 0,
    transcript_json   TEXT,
    report_text       TEXT,
    created_at        TIMESTAMP    NOT NULL DEFAULT now(),
    finished_at       TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_subagent_run_session_time ON subagent_runs(parent_session_id, created_at);
COMMENT ON TABLE subagent_runs IS '子智能体执行记录(V4.1 多 Agent): 面板列表 + 只读子对话转录';
COMMENT ON COLUMN subagent_runs.task_call_id IS '父回合 task 工具的 tool_call_id，用于实时项与持久化项对齐';
COMMENT ON COLUMN subagent_runs.transcript_json IS '子对话消息转录 JSON（user/assistant/tool，不含 system 契约）';
COMMENT ON COLUMN subagent_runs.report_text IS '回传父模型的结案报告原文';
COMMENT ON COLUMN session_worktrees.merged_at IS '合并回基础分支的时间（status=merged）';
COMMENT ON COLUMN session_worktrees.cleaned_at IS '清理 worktree 目录与分支的时间（status=cleaned）';

-- =============================================================================
-- V4.2 健康度聚合专用列: 只存 rag/web 步骤, 避免健康度接口每次解析数百 MB 的完整 steps_json
-- =============================================================================
ALTER TABLE llm_call_logs ADD COLUMN IF NOT EXISTS health_steps_json TEXT;
COMMENT ON COLUMN llm_call_logs.health_steps_json IS '健康度聚合专用的 rag/web 步骤摘要(JSON 数组)';
-- 存量回填（升级已有库时手工执行一次；新库没有历史日志，无需执行）：
-- UPDATE llm_call_logs
-- SET health_steps_json = COALESCE((
--     SELECT json_agg(s)::text
--     FROM json_array_elements(CAST(regexp_replace(steps_json, '\\+u0000', '', 'g') AS json)) s
--     WHERE s->>'kind' IN ('rag','web')
-- ), '[]')
-- WHERE health_steps_json IS NULL AND steps_json IS NOT NULL;
-- 注意：steps_json 里可能含 \u0000 转义，PG 的 json 类型不接受，所以回填前先去掉这类转义。
