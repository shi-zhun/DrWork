package com.drwork.agent.workspace;

import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 工作区文件写操作锁（V4.1 并行子智能体）。
 * <p>
 * 为什么需要：同一回合并发跑多个子智能体时，写/改/删会交错进入
 * {@code WorkspaceJournal.begin → 改文件 → commit}。两个子任务同时改同一文件时，
 * 后一个的 beforeSha 可能不是前一个的 afterSha，撤回本轮（applyEarliest）拿到的快照就对不上，
 * 结果不可解释。按 workspaceId 共用一把进程内锁串行化整个落盘段即可：模型调用与只读工具仍然并行，
 * 阻塞时间只是一次磁盘写入。
 * <p>
 * 个人自部署单实例口径（同 {@code WorkspaceGitLocks}），不做跨进程锁。
 */
@Component
public class WorkspaceFileLocks {

    private final ConcurrentHashMap<String, ReentrantLock> locks = new ConcurrentHashMap<>();

    public ReentrantLock lockFor(String workspaceId) {
        return locks.computeIfAbsent(workspaceId == null ? "" : workspaceId, k -> new ReentrantLock());
    }
}
