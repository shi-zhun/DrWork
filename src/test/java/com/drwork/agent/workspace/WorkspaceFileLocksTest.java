package com.drwork.agent.workspace;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 并行子智能体的工作区写锁：同 workspaceId 共用一把锁，不同 workspace 互不阻塞。
 */
class WorkspaceFileLocksTest {

    @Test
    @DisplayName("同一 workspace 共用一把锁, 不同 workspace 互不阻塞")
    void lockIsPerWorkspace() throws Exception {
        WorkspaceFileLocks locks = new WorkspaceFileLocks();
        assertSame(locks.lockFor("w1"), locks.lockFor("w1"));
        assertSame(locks.lockFor(null), locks.lockFor(""), "空 ID 归到同一个兜底桶");

        ReentrantLock held = locks.lockFor("w1");
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread holder = new Thread(() -> {
            held.lock();
            try {
                locked.countDown();
                release.await(3, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                held.unlock();
            }
        });
        holder.start();
        try {
            assertTrue(locked.await(3, TimeUnit.SECONDS));
            assertFalse(locks.lockFor("w1").tryLock(50, TimeUnit.MILLISECONDS),
                    "同 workspace 的写操作必须串行");
            assertTrue(locks.lockFor("w2").tryLock(50, TimeUnit.MILLISECONDS),
                    "不同 workspace 不能互相阻塞");
            locks.lockFor("w2").unlock();
        } finally {
            release.countDown();
            holder.join(3000);
        }
    }
}
