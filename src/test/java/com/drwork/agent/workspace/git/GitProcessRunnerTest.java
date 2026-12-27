package com.drwork.agent.workspace.git;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** GitProcessRunner：参数数组调用、非零退出码透传、不经 shell。 */
class GitProcessRunnerTest {

    @TempDir
    Path dir;

    @Test
    void 执行git版本命令() {
        GitProcessRunner runner = new GitProcessRunner();
        GitProcessRunner.Result r = runner.run(dir, List.of("--version"), 5);
        assumeTrue(r.output().contains("git version") || r.exitCode() != 0,
                "本机未安装 git，跳过");
        assertTrue(r.ok(), "git --version 应成功: " + r.output());
        assertTrue(r.output().toLowerCase().contains("git version"));
        assertFalse(r.timedOut());
    }

    @Test
    void 参数不经过shell注入() {
        GitProcessRunner runner = new GitProcessRunner();
        GitProcessRunner.Result r = runner.run(dir,
                List.of("rev-parse", "--verify", "--quiet", "x; echo pwned"), 5);
        assumeTrue(!r.output().contains("fatal: not a git repository") || r.exitCode() != 0,
                "本机未安装 git，跳过");
        // 参数被当作一个整体 ref 传给 git，若经过 shell 就会被拆成 `x` 与 `echo pwned`
        assertFalse(r.output().contains("pwned"), "不应执行注入的命令: " + r.output());
        assertFalse(r.ok(), "不存在的 ref 应返回非零退出码");
    }
}
