package com.drwork.agent;

import org.h2.tools.RunScript;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** V4.0 增量脚本的幂等性与存量回填回归。 */
class V40SchemaMigrationTest {

    @Test
    @DisplayName("V4.0 脚本执行两次不报错，存量工作会话与空间授权正确迁移")
    void appliesTwiceAndBackfillsLegacyRows() throws Exception {
        String jdbcUrl = "jdbc:h2:mem:v40_" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";
        try (Connection connection = DriverManager.getConnection(jdbcUrl, "sa", "");
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE sessions (id VARCHAR(64) PRIMARY KEY, workspace_id VARCHAR(64), model VARCHAR(128))");
            statement.execute("CREATE TABLE workspaces (id VARCHAR(64) PRIMARY KEY, access_level VARCHAR(16) NOT NULL)");
            // V4.0 段落在 messages 上建唯一索引: 这是 v2.0 就存在的基表, 这里补齐最小列,
            // 否则脚本在"只有增量表"的空库上跑不通 —— 真实库不会缺这张表
            statement.execute("CREATE TABLE messages (id BIGSERIAL PRIMARY KEY, session_id VARCHAR(64), seq INT, role VARCHAR(16), content TEXT, model VARCHAR(64), vision_model VARCHAR(64))");
            // 模型逻辑主键迁移段会 UPDATE 这些存量表: 同样按最小形态补齐
            statement.execute("CREATE TABLE agent_definitions (id VARCHAR(64) PRIMARY KEY, model VARCHAR(128))");
            statement.execute("CREATE TABLE agent_definition_versions (id VARCHAR(64) PRIMARY KEY, model VARCHAR(128))");
            statement.execute("CREATE TABLE scheduled_tasks (id VARCHAR(64) PRIMARY KEY, model VARCHAR(128))");
            statement.execute("CREATE TABLE context_compactions (id VARCHAR(64) PRIMARY KEY, model VARCHAR(64))");
            statement.execute("CREATE TABLE message_feedback (id VARCHAR(64) PRIMARY KEY, model VARCHAR(64))");
            statement.execute("CREATE TABLE llm_usage_logs (id BIGSERIAL PRIMARY KEY, model VARCHAR(128))");
            statement.execute("CREATE TABLE projects (id VARCHAR(64) PRIMARY KEY, default_model VARCHAR(64))");
            statement.execute("CREATE TABLE generations (id VARCHAR(64) PRIMARY KEY, model VARCHAR(64))");
            // V4.0 段落给自定义模型补思考档位列: 这张表由 v3.1 建, 这里同样补齐最小形态
            statement.execute("CREATE TABLE user_model_configs (id VARCHAR(64) PRIMARY KEY)");
            // 脚本末尾给知识库补默认向量模型: 这张表由 v2.0 建, 同样补齐最小列
            statement.execute("CREATE TABLE knowledge_bases (id VARCHAR(64) PRIMARY KEY, embedding_model VARCHAR(64))");
            // 安全加固段给 users 补 token_version 列: 这张表由 v2.0 建, 同样补齐最小形态
            statement.execute("CREATE TABLE users (id VARCHAR(64) PRIMARY KEY)");
            // 健康度聚合专用列迁移段会给 llm_call_logs 加 health_steps_json: 这张表由 v3.0 建, 这里补齐最小形态
            statement.execute("CREATE TABLE llm_call_logs (id VARCHAR(64) PRIMARY KEY)");
            statement.execute("INSERT INTO sessions(id, workspace_id) VALUES ('legacy_agent', 'ws_1'), ('legacy_chat', NULL)");
            statement.execute("INSERT INTO workspaces(id, access_level) VALUES ('ws_1', 'WRITE')");
            // 模型逻辑主键迁移: 每张存量表插一行旧 name, 跑完脚本后逐表断言新主键
            statement.execute("INSERT INTO sessions(id, model) VALUES ('legacy_model', 'deepseek-chat')");
            statement.execute("INSERT INTO messages(id, model, vision_model) VALUES (1, 'zhipu-chat', 'qwen-chat')");
            statement.execute("INSERT INTO agent_definitions(id, model) VALUES ('legacy_def', 'deepseek-chat')");
            statement.execute("INSERT INTO agent_definition_versions(id, model) VALUES ('legacy_ver', 'kimi-chat')");
            statement.execute("INSERT INTO scheduled_tasks(id, model) VALUES ('legacy_task', 'hunyuan-chat')");
            statement.execute("INSERT INTO context_compactions(id, model) VALUES ('legacy_compaction', 'minimax-chat')");
            statement.execute("INSERT INTO message_feedback(id, model) VALUES ('legacy_feedback', 'ernie-chat')");
            statement.execute("INSERT INTO llm_usage_logs(id, model) VALUES (1, 'deepseek-pro-chat')");
            statement.execute("INSERT INTO projects(id, default_model) VALUES ('legacy_project', 'qwen-image')");
            statement.execute("INSERT INTO generations(id, model) VALUES ('legacy_gen', 'kling-video')");

            Path script = Path.of("docs/sql/v4.0_schema.sql");
            // 注释文本自身含分号，不能用 split(";") 切 SQL；交给 H2 的脚本解析器处理引号边界。
            RunScript.execute(connection, Files.newBufferedReader(script, StandardCharsets.UTF_8));
            RunScript.execute(connection, Files.newBufferedReader(script, StandardCharsets.UTF_8));

            assertEquals("agent", queryString(statement,
                    "SELECT mode FROM sessions WHERE id = 'legacy_agent'"));
            assertEquals("chat", queryString(statement,
                    "SELECT mode FROM sessions WHERE id = 'legacy_chat'"));
            assertFalse(queryBoolean(statement,
                    "SELECT exec_enabled FROM workspaces WHERE id = 'ws_1'"));

            // 脚本执行两次后旧标识仍应全部是新主键(幂等, 不会被二次改写)
            assertEquals("DeepSeek-V4.1-Flash", queryString(statement,
                    "SELECT model FROM sessions WHERE id = 'legacy_model'"));
            assertEquals("glm-5.3", queryString(statement, "SELECT model FROM messages WHERE id = 1"));
            assertEquals("qwen3.8-flash", queryString(statement, "SELECT vision_model FROM messages WHERE id = 1"));
            assertEquals("DeepSeek-V4.1-Flash", queryString(statement,
                    "SELECT model FROM agent_definitions WHERE id = 'legacy_def'"));
            assertEquals("kimi-k3", queryString(statement,
                    "SELECT model FROM agent_definition_versions WHERE id = 'legacy_ver'"));
            assertEquals("hy4", queryString(statement,
                    "SELECT model FROM scheduled_tasks WHERE id = 'legacy_task'"));
            assertEquals("MiniMax-M3.1-Flash", queryString(statement,
                    "SELECT model FROM context_compactions WHERE id = 'legacy_compaction'"));
            assertEquals("ernie-5.1", queryString(statement,
                    "SELECT model FROM message_feedback WHERE id = 'legacy_feedback'"));
            assertEquals("deepseek-v4-pro", queryString(statement,
                    "SELECT model FROM llm_usage_logs WHERE id = 1"));
            assertEquals("qwen-image-2.0-pro-2026-06-22", queryString(statement,
                    "SELECT default_model FROM projects WHERE id = 'legacy_project'"));
            assertEquals("kling-v1", queryString(statement,
                    "SELECT model FROM generations WHERE id = 'legacy_gen'"));

            statement.execute("INSERT INTO sessions(id) VALUES ('new_chat')");
            statement.execute("INSERT INTO workspaces(id, access_level) VALUES ('ws_2', 'READ')");
            assertEquals("chat", queryString(statement, "SELECT mode FROM sessions WHERE id = 'new_chat'"));
            assertFalse(queryBoolean(statement, "SELECT exec_enabled FROM workspaces WHERE id = 'ws_2'"));
        }
    }

    private static String queryString(Statement statement, String sql) throws Exception {
        try (ResultSet result = statement.executeQuery(sql)) {
            result.next();
            return result.getString(1);
        }
    }

    private static boolean queryBoolean(Statement statement, String sql) throws Exception {
        try (ResultSet result = statement.executeQuery(sql)) {
            result.next();
            return result.getBoolean(1);
        }
    }
}
