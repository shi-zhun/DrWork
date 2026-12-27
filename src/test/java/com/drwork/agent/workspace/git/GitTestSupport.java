package com.drwork.agent.workspace.git;

import com.drwork.agent.entity.WorkspaceEntity;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Git 分支测试的公共夹具：真实 git 仓库（零外部服务、不联网）。 */
final class GitTestSupport {

    private GitTestSupport() {
    }

    record GitResult(int code, String out) {
    }

    static boolean available() {
        try {
            Process p = new ProcessBuilder("git", "--version").redirectErrorStream(true).start();
            return p.waitFor(5, java.util.concurrent.TimeUnit.SECONDS) && p.exitValue() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    static GitResult run(Path dir, String... args) {
        try {
            ProcessBuilder pb = new ProcessBuilder(buildCmd(args));
            pb.directory(dir.toFile());
            pb.redirectErrorStream(true);
            pb.environment().put("GIT_TERMINAL_PROMPT", "0");
            pb.environment().put("LC_ALL", "C");
            Process p = pb.start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int code = p.waitFor();
            return new GitResult(code, out);
        } catch (Exception e) {
            throw new IllegalStateException("执行 git 失败: " + List.of(args), e);
        }
    }

    private static String[] buildCmd(String... args) {
        String[] cmd = new String[args.length + 1];
        cmd[0] = "git";
        System.arraycopy(args, 0, cmd, 1, args.length);
        return cmd;
    }

    static String git(Path dir, String... args) {
        GitResult r = run(dir, args);
        assertEquals(0, r.code(), () -> "git " + List.of(args) + " 失败: " + r.out());
        return r.out();
    }

    static void config(Path repo) {
        git(repo, "config", "user.email", "test@example.com");
        git(repo, "config", "user.name", "Test");
        git(repo, "config", "core.autocrlf", "false");
    }

    static Path newRepo(Path base) throws IOException {
        Path repo = Files.createTempDirectory(base, "repo");
        git(repo, "init");
        git(repo, "symbolic-ref", "HEAD", "refs/heads/main");
        config(repo);
        return repo;
    }

    static Path newBareRemote(Path base) throws IOException {
        Path bare = Files.createTempDirectory(base, "remote");
        git(bare, "init", "--bare");
        git(bare, "symbolic-ref", "HEAD", "refs/heads/main");
        return bare;
    }

    static Path cloneFrom(Path base, Path bare) throws IOException {
        Path work = Files.createTempDirectory(base, "work");
        git(base, "clone", bare.toString(), work.toString());
        config(work);
        return work;
    }

    static void commit(Path repo, String file, String content, String msg) throws IOException {
        Files.writeString(repo.resolve(file), content);
        git(repo, "add", "--", file);
        git(repo, "commit", "-m", msg);
    }

    static String branch(Path repo) {
        return git(repo, "branch", "--show-current").trim();
    }

    static WorkspaceEntity workspace(Path repo) {
        WorkspaceEntity w = new WorkspaceEntity();
        w.setId("ws_" + Math.abs(repo.getFileName().toString().hashCode()));
        w.setName(repo.getFileName().toString());
        w.setRootPath(repo.toAbsolutePath().normalize().toString());
        return w;
    }

    static GitDtos.CheckoutCommand local(String name, String strategy, String msg, List<String> paths) {
        return new GitDtos.CheckoutCommand("local", name, null, null, strategy, msg, paths);
    }

    static GitDtos.CheckoutCommand remote(String name, String remote, String localName, String strategy) {
        return new GitDtos.CheckoutCommand("remote", name, remote, localName, strategy, null, null);
    }
}
