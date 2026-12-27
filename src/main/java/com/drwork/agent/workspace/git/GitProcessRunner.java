package com.drwork.agent.workspace.git;

import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.common.util.ProcessEnvAllowlist;
import com.drwork.agent.workspace.sandbox.SandboxExecutor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Git CLI 执行器：参数数组直接拉起 git（不经 shell）。
 * <p>
 * <b>为什么不复用 WorkspaceExecService</b>：那是给模型用的命令执行（受空间「允许执行命令」开关、
 * 黑名单、审批门约束）；分支切换是用户在界面上的显式操作，需要由后端自己完成且不能依赖模型权限。
 * 但安全口径一致：参数数组免疫注入、环境变量走白名单（不带部署密钥）、禁交互认证（{@code GIT_TERMINAL_PROMPT=0}）、
 * 超时杀整棵进程树、输出有上限。
 */
@Slf4j
@Component
public class GitProcessRunner {

    /** git 子进程固定前置参数：禁分页器、路径不转义（中文/空格原样输出） */
    private static final List<String> GLOBAL_ARGS = List.of(
            "git", "--no-pager", "-c", "core.quotepath=false");

    private static final int MAX_OUTPUT_BYTES = SandboxExecutor.MAX_OUTPUT_BYTES;

    /** 一次 git 调用的结果；timedOut=true 时 exitCode 固定为 -1 */
    public record Result(int exitCode, String output, boolean timedOut) {
        public boolean ok() {
            return !timedOut && exitCode == 0;
        }
    }

    /**
     * 执行 git 命令。
     *
     * @param cwd            工作目录（空间根 / worktree 根）
     * @param args           拼接在全局参数后的 git 参数（每项独立传参，不拼字符串）
     * @param timeoutSeconds 超时秒数；超时强杀进程树并把 timedOut 标记带回
     */
    public Result run(Path cwd, List<String> args, int timeoutSeconds) {
        List<String> cmd = new ArrayList<>(GLOBAL_ARGS.size() + args.size());
        cmd.addAll(GLOBAL_ARGS);
        cmd.addAll(args);
        Process process = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(cwd.toFile());
            // 环境变量白名单：git 只需要 PATH/HOME/SystemRoot 这类系统变量，不能带出 JWT_SECRET 等部署密钥
            pb.environment().clear();
            pb.environment().putAll(ProcessEnvAllowlist.filtered());
            // 禁止 git 弹出终端认证提示：远程无凭据时立即失败，否则 fetch 会挂住请求线程
            pb.environment().put("GIT_TERMINAL_PROMPT", "0");
            pb.environment().put("LC_ALL", "C");
            pb.redirectErrorStream(true);

            process = pb.start();
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            Process running = process;
            Thread reader = new Thread(() -> drain(running, buffer), "git-reader");
            reader.setDaemon(true);
            reader.start();

            int timeout = Math.max(1, timeoutSeconds);
            boolean finished = process.waitFor(timeout, TimeUnit.SECONDS);
            if (!finished) {
                killTree(process);
                process.waitFor(2, TimeUnit.SECONDS);
            }
            reader.join(1500);
            String output = buffer.toString(StandardCharsets.UTF_8);
            if (!finished) {
                return new Result(-1, output, true);
            }
            return new Result(process.exitValue(), output, false);
        } catch (IOException e) {
            if (process != null) killTree(process);
            throw new BusinessException(503, "无法执行 git 命令，请确认部署环境已安装 git");
        } catch (InterruptedException e) {
            if (process != null) killTree(process);
            Thread.currentThread().interrupt();
            throw new BusinessException(500, "git 命令被中断");
        }
    }

    /** 与 HostProcessExecutor 同口径：只杀壳层会留下孙进程继续写文件 */
    private static void killTree(Process process) {
        process.descendants().forEach(handle -> {
            try {
                handle.destroyForcibly();
            } catch (Exception ignored) {
                // 进程可能刚好自己退出
            }
        });
        process.destroyForcibly();
    }

    /** 边跑边读，超过上限后继续读但丢弃，避免管道写满卡死子进程 */
    private static void drain(Process process, ByteArrayOutputStream buffer) {
        byte[] chunk = new byte[8192];
        try (InputStream in = process.getInputStream()) {
            int read;
            int total = 0;
            while ((read = in.read(chunk)) != -1) {
                if (total >= MAX_OUTPUT_BYTES) continue;
                int take = Math.min(read, MAX_OUTPUT_BYTES - total);
                buffer.write(chunk, 0, take);
                total += take;
            }
        } catch (IOException e) {
            log.debug("读取 git 输出结束: {}", e.getMessage());
        }
    }
}
