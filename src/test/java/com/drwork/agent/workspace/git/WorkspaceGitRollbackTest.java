package com.drwork.agent.workspace.git;

import com.drwork.agent.audit.AuditService;
import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.workspace.GitConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static com.drwork.agent.workspace.git.GitTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.mock;

/**
 * 切换失败回滚：用「被忽略的未跟踪文件阻挡目标分支检出」构造真实 checkout 失败，
 * 验证三种策略都不残留中间态、不丢用户改动。
 */
class WorkspaceGitRollbackTest {

    @TempDir
    Path temp;

    private WorkspaceGitService service;

    @BeforeEach
    void setUp() {
        assumeTrue(available(), "本机未安装 git，跳过回滚测试");
        GitConfig cfg = new GitConfig();
        cfg.setEnabled(true);
        cfg.setCheckoutTimeoutSeconds(20);
        service = new WorkspaceGitService(cfg, new GitProcessRunner(), mock(AuditService.class), new WorkspaceGitLocks());
    }

    /**
     * 构造真实 checkout 失败：feature 分支已在另一个 worktree 检出，
     * 主工作树执行 {@code git checkout feature} 会被 git 拒绝（already checked out at ...）。
     */
    private Path repoWithCheckoutConflict() throws Exception {
        Path repo = newRepo(temp);
        commit(repo, "a.txt", "one", "init");
        git(repo, "branch", "feature");
        Path wt = Files.createTempDirectory(temp, "wt");
        git(repo, "worktree", "add", wt.toString(), "feature");
        return repo;
    }

    @Test
    void COMMIT切换失败回滚提交且改动不丢() throws Exception {
        Path repo = repoWithCheckoutConflict();
        String origHead = git(repo, "rev-parse", "HEAD").trim();
        Files.writeString(repo.resolve("a.txt"), "two");

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.checkout(workspace(repo), local("feature", "COMMIT", "wip", null), "u1"));
        assertEquals(500, e.getCode());
        assertTrue(e.getMessage().contains("已回滚"), e.getMessage());

        assertEquals("main", branch(repo));
        assertEquals(origHead, git(repo, "rev-parse", "HEAD").trim(), "临时提交必须被撤回");
        assertEquals("two", Files.readString(repo.resolve("a.txt")));
        assertTrue(git(repo, "stash", "list").trim().isEmpty());
    }

    @Test
    void DISCARD切换失败回滚且内部stash被清理() throws Exception {
        Path repo = repoWithCheckoutConflict();
        Files.writeString(repo.resolve("a.txt"), "two");

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.checkout(workspace(repo), local("feature", "DISCARD", null, null), "u1"));
        assertEquals(500, e.getCode());
        assertTrue(e.getMessage().contains("已回滚"), e.getMessage());

        assertEquals("main", branch(repo));
        assertEquals("two", Files.readString(repo.resolve("a.txt")));
        assertTrue(git(repo, "stash", "list").trim().isEmpty(), "回滚恢复后应清理内部临时 stash");
    }

    @Test
    void STASH切换失败回滚且stash记录保留() throws Exception {
        Path repo = repoWithCheckoutConflict();
        Files.writeString(repo.resolve("a.txt"), "two");

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.checkout(workspace(repo), local("feature", "STASH", null, null), "u1"));
        assertEquals(500, e.getCode());
        assertTrue(e.getMessage().contains("已回滚"), e.getMessage());

        assertEquals("main", branch(repo));
        assertEquals("two", Files.readString(repo.resolve("a.txt")));
        assertFalse(git(repo, "stash", "list").trim().isEmpty(), "STASH 策略的条目应保留");
    }
}
