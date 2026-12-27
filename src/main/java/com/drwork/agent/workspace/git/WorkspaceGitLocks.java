package com.drwork.agent.workspace.git;

import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 空间 Git 写操作锁 (V4.2)。
 * <p>
 * 为什么单独成 bean：分支切换（git-branch）与 Worktree 创建（worktree-task）操作的是同一个仓库，
 * 两个动作并发执行会竞争 index/refs 锁；按 workspaceId 共用同一把进程内锁串行即可。
 * 个人自部署单实例口径（constitution 第 0 条），不做跨进程锁。
 */
@Component
public class WorkspaceGitLocks {

    private final ConcurrentHashMap<String, ReentrantLock> locks = new ConcurrentHashMap<>();

    public ReentrantLock lockFor(String workspaceId) {
        return locks.computeIfAbsent(workspaceId == null ? "" : workspaceId, k -> new ReentrantLock());
    }
}
