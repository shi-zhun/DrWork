package com.drwork.agent.repository;

import com.drwork.agent.entity.LlmCallLogEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;

@Repository
public interface LlmCallLogRepository extends JpaRepository<LlmCallLogEntity, String> {

    /**
     * 分页查询调用链日志(按时间倒序), 支持按来源筛选。
     *
     * <p><b>放在一个 {@code @Query} 里而不是派生四个方法名</b>: 组合是
     * (全部用户 / 指定用户) × (全部来源 / 指定来源), 派生写法要四个几乎相同的方法;
     * 更麻烦的是"来源=user"必须把 {@code source IS NULL} 也算进去 ——
     * V3.3 之前没有该列, 存量行全是 null, 而那时只有用户对话会写日志,
     * 按 {@code source='user'} 精确匹配会让历史记录凭空消失在筛选结果里。
     *
     * @param userId null 表示不限用户(管理员全局视图)
     * @param sessionId null 表示不限会话。按会话查是排查"重新生成到底调了几次模型"的关键:
     *                  消息可以被重试/撤回删掉, 调用链不会 —— 两者条数一比就能判断删除是否生效
     * @param source null 表示不限来源
     */
    @Query("SELECT e FROM LlmCallLogEntity e "
            + "WHERE (:userId IS NULL OR e.userId = :userId) "
            + "AND (:sessionId IS NULL OR e.sessionId = :sessionId) "
            + "AND (:source IS NULL OR e.source = :source "
            + "     OR (:source = 'user' AND e.source IS NULL)) "
            + "ORDER BY e.createdAt DESC")
    Page<LlmCallLogEntity> findForList(@Param("userId") String userId,
                                       @Param("sessionId") String sessionId,
                                       @Param("source") String source,
                                       Pageable pageable);

    /**
     * 查询时间窗口内的调用链日志, 供检索健康度 / 联网健康度聚合使用。
     *
     * <p><b>为什么读 health_steps_json 而不是 steps_json</b>: 实测 30 天 290 条日志的 steps_json
     * 合计约 206MB (单条最大 50MB, 主要是每轮 LLM 的完整上下文消息), 而健康度只需要其中很小的
     * rag / web 步骤。写入时已把它们存进 health_steps_json; 这里用别名 steps_json 返回给调用方,
     * 服务层无需改动, 也不再传输/解析庞大的完整步骤。
     * <p>旧数据在迁移时需回填 health_steps_json; 未回填的行回退读原 steps_json (正确但较慢),
     * 避免升级后健康度历史数据凭空消失。
     *
     * <p>约定与 {@code LlmUsageLogRepository} 一致: 窗口左闭;
     * {@code userId} 传 null 表示不限用户(管理员全局视图)。
     * 调用方须通过 {@link Pageable} 传扫描上限, 避免大数据量下一次拉全表。
     * 返回的实体只有 id / userId / createdAt / stepsJson 有值, 其余字段为 null ——
     * 调用方只应读取这四个字段。
     */
    @Query(value = "SELECT l.id AS id, l.turn_id AS turn_id, l.user_id AS user_id, l.session_id AS session_id, "
            + "l.source AS source, l.user_message AS user_message, l.end_signal AS end_signal, "
            + "l.llm_calls AS llm_calls, l.tool_steps AS tool_steps, l.total_in_tokens AS total_in_tokens, "
            + "l.total_out_tokens AS total_out_tokens, l.total_duration_ms AS total_duration_ms, "
            + "l.chain AS chain, l.failed_step AS failed_step, l.error_message AS error_message, "
            + "l.created_at AS created_at, l.health_steps_json AS health_steps_json, "
            + "COALESCE(NULLIF(l.health_steps_json, ''), l.steps_json) AS steps_json "
            + "FROM llm_call_logs l "
            + "WHERE (CAST(:userId AS text) IS NULL OR l.user_id = CAST(:userId AS text)) "
            + "AND l.created_at >= :from "
            + "ORDER BY l.created_at ASC", nativeQuery = true)
    List<LlmCallLogEntity> findForHealthAggregation(@Param("userId") String userId,
                                                    @Param("from") LocalDateTime from,
                                                    Pageable pageable);

    /**
     * 会话被删除时解除引用 (V3.3)。
     *
     * <p><b>为什么置空而不是删行</b>: 调用链日志的用途是观测与成本核算 ——
     * token 数、耗时、失败率、来源分布都靠它, 而会话只是"能跳回去看"的那条线索。
     * 定时任务按分钟级跑、会话只保留最近 20 条, 若跟着删日志, 几天前的失败记录就一起没了,
     * 等于把"排查用的证据"交给"控制存储量的清理策略"决定。故只断开跳转链接, 保留统计。
     *
     * <p>批量 UPDATE 必须显式 {@code @Modifying}: 派生删除/更新方法由 Spring Data 自动处理,
     * 而 {@code @Query} 的写操作不加注解会直接抛 {@code InvalidDataAccessApiUsageException}。
     *
     * <p><b>为什么是 {@code flushAutomatically} 而不是更常见的 {@code clearAutomatically}</b>:
     * 本方法在"删会话"的事务里执行, 此时 sessionRepository / messageRepository 的删除还排在
     * Hibernate 的动作队列里没落库; {@code clear()} 会把队列一起清掉, 表现为<b>删除静默失效</b>
     * (日志显示删过, 库里一行没少)。{@code flush()} 则先把待执行的删除刷下去, 再执行本更新。
     */
    @Modifying(flushAutomatically = true)
    @Query("UPDATE LlmCallLogEntity e SET e.sessionId = NULL WHERE e.sessionId = :sessionId")
    int detachSession(@Param("sessionId") String sessionId);
}
