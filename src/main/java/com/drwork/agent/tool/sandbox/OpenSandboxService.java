package com.drwork.agent.tool.sandbox;

import com.alibaba.opensandbox.sandbox.Sandbox;
import com.alibaba.opensandbox.sandbox.config.ConnectionConfig;
import com.alibaba.opensandbox.sandbox.domain.models.execd.executions.Execution;
import com.alibaba.opensandbox.sandbox.domain.models.execd.executions.ExecutionError;
import com.alibaba.opensandbox.sandbox.domain.models.execd.executions.OutputMessage;
import com.alibaba.opensandbox.sandbox.domain.models.execd.executions.RunCommandRequest;
import com.alibaba.opensandbox.sandbox.domain.models.execd.filesystem.WriteEntry;
import com.alibaba.opensandbox.sandbox.domain.models.sandboxes.NetworkPolicy;
import com.drwork.agent.config.ToolsProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Semaphore;

/**
 * OpenSandbox 执行服务(V3.1 F-43) —— 与沙箱中间件交互的<b>唯一出口</b>。
 * <p>
 * <b>架构</b>: 本类只连 opensandbox-server 的 HTTP, <b>不持有 docker.sock</b>;
 * 沙箱的隔离(独立容器 / 禁网 / 资源配额 / 非 root / 单命令超时)由服务端实施 ——
 * 这正是选择"沙箱即服务"而非"自研 docker CLI"的核心收益。
 * <p>
 * <b>生命周期</b>: 每次执行 = 创建沙箱 → 写入代码 → 执行 → 取输出 → <b>显式销毁</b>。
 * 无状态、无挂载、无复用, 与前文场景收敛结论(纯计算)一致。
 * <p>
 * <b>并发</b>: 全局信号量按 {@code maxConcurrent} 限流, 争不到直接拒绝而非排队 ——
 * 避免一次对话把宿主资源打满, 也避免请求在队列里堆积导致雪崩。
 *
 * @see CodeInterpreterTool
 */
@Slf4j
@Service
public class OpenSandboxService {

    /** 沙箱内代码文件路径(容器内可写临时区) */
    private static final String CODE_PATH = "/tmp/dcdr_code.py";

    /** 技能整包在一次性沙箱内的落点(执行完随容器销毁) */
    private static final String SKILL_ROOT = "/tmp/drwork-skill";

    /** 执行命令(直接参数形式, 不经 shell, 避免命令注入) */
    private static final String RUN_COMMAND = "python -I -B " + CODE_PATH;

    /** 沙箱内以非 root 身份执行(65534 = nobody) */
    private static final int SANDBOX_UID = 65534;

    /** 沙箱内以非 root 组执行 */
    private static final int SANDBOX_GID = 65534;

    /** 代码文件权限 rw-r--r-- */
    private static final int CODE_FILE_MODE = 644;

    /** 连接超时冗余(秒): 覆盖沙箱创建 + 就绪等待 + 执行 */
    private static final int CONNECTION_TIMEOUT_MARGIN_SECONDS = 30;

    private final ToolsProperties.SandboxConfig config;

    /** 全局并发闸 */
    private final Semaphore concurrency;

    public OpenSandboxService(ToolsProperties toolsProperties) {
        this.config = toolsProperties.getSandbox();
        this.concurrency = new Semaphore(Math.max(1, config.getMaxConcurrent()));
    }

    /**
     * 单次沙箱执行结果。
     *
     * @param output      stdout(+ stderr) 文本, 失败/拒绝时为 null
     * @param exitCode    进程退出码, 未知为 null
     * @param durationMs  端到端耗时(含沙箱创建与销毁)
     * @param ok          是否正常结束(退出码 0 且未超时)
     * @param rejected    是否因并发闸被拒(未真正执行)
     * @param timedOut    是否因超时终止
     * @param message     失败原因(供审计与排查), 正常为 null
     */
    public record SandboxExecResult(String output, Integer exitCode, long durationMs,
                                    boolean ok, boolean rejected, boolean timedOut, String message) {

        static SandboxExecResult rejected(String message) {
            return new SandboxExecResult(null, null, 0, false, true, false, message);
        }

        static SandboxExecResult failure(String message, long durationMs) {
            return new SandboxExecResult(null, null, durationMs, false, false, false, message);
        }
    }

    /**
     * 在沙箱中执行一段 Python 代码。
     * <p>
     * 本方法不抛异常: 所有失败都收敛为 {@link SandboxExecResult#message()}, 由调用方决定如何回灌模型。
     */
    public SandboxExecResult execute(String code) {
        return execute(code, List.of());
    }

    /**
     * 在沙箱中执行一段 Python 代码，并传入命令行参数（argv）。
     * <p>
     * 参数走 {@code argv} 而非拼进 command 字符串：SDK 文档写明 argv 不做 shell 展开，
     * 避免参数里的元字符被当成命令执行。为空时与 {@link #execute(String)} 完全等价。
     */
    public SandboxExecResult execute(String code, List<String> args) {
        if (!concurrency.tryAcquire()) {
            log.warn("沙箱并发已达上限({}), 本次执行被拒绝", config.getMaxConcurrent());
            return SandboxExecResult.rejected(
                    "沙箱繁忙(并发上限 " + config.getMaxConcurrent() + "), 请稍后重试");
        }

        long startNanos = System.nanoTime();
        Sandbox sandbox = null;
        try {
            sandbox = createSandbox();
            writeCode(sandbox, code);
            long runStart = System.nanoTime();
            Execution execution = runCode(sandbox, args);
            long runElapsedMs = elapsedMs(runStart);
            long durationMs = elapsedMs(startNanos);
            SandboxExecResult result = toResult(execution, durationMs,
                    isTimedOut(execution.getError(), execution.getExitCode(), runElapsedMs,
                            config.getExecutionTimeoutSeconds()));
            log.info("沙箱执行完成: exitCode={}, 耗时 {}ms, 输出 {} 字符",
                    result.exitCode(), durationMs,
                    result.output() == null ? 0 : result.output().length());
            return result;
        } catch (Exception e) {
            long durationMs = elapsedMs(startNanos);
            log.error("沙箱执行失败(耗时 {}ms): {}", durationMs, e.getMessage(), e);
            return SandboxExecResult.failure("沙箱执行失败: " + e.getMessage(), durationMs);
        } finally {
            // 必须显式 kill —— close() 只释放本地句柄, 不会终止远端沙箱实例
            killQuietly(sandbox);
            concurrency.release();
        }
    }

    /**
     * 在一次性隔离容器里执行技能脚本：上传整包文本文件到 {@code /tmp/drwork-skill}，
     * 按调用方给定的解释器命令 + 脚本路径 + argv 执行。
     * <p>
     * <b>为什么和 {@link #execute(String, List)} 分开</b>: 技能脚本可以带 references/assets/scripts
     * 多文件与任意后缀，镜像也要能跑 node/sh，不是纯 Python 代码片段；但隔离口径完全复用同一套
     * （禁网、非 root、资源配额、超时、并发闸），并且绝不退回宿主。
     */
    public SandboxExecResult executeSkill(Map<String, String> files, String scriptPath,
                                          List<String> interpreter, List<String> args,
                                          String image, int timeoutSeconds) {
        if (!concurrency.tryAcquire()) {
            log.warn("沙箱并发已达上限({}), 技能脚本执行被拒绝", config.getMaxConcurrent());
            return SandboxExecResult.rejected(
                    "沙箱繁忙(并发上限 " + config.getMaxConcurrent() + "), 请稍后重试");
        }
        long startNanos = System.nanoTime();
        Sandbox sandbox = null;
        try {
            int execTimeout = Math.max(1, timeoutSeconds);
            sandbox = createSandbox(image, Math.max(config.getTimeoutSeconds(), execTimeout + 30), execTimeout);
            writeSkillFiles(sandbox, files);
            List<String> argv = new java.util.ArrayList<>(interpreter);
            argv.add(SKILL_ROOT + "/" + scriptPath);
            if (args != null) argv.addAll(args);
            long runStart = System.nanoTime();
            Execution execution = runArgv(sandbox, argv, execTimeout);
            long runElapsedMs = elapsedMs(runStart);
            SandboxExecResult result = toResult(execution, elapsedMs(startNanos),
                    isTimedOut(execution.getError(), execution.getExitCode(), runElapsedMs, execTimeout));
            log.info("技能沙箱执行完成: exitCode={}, timedOut={}, 耗时 {}ms, 输出 {} 字符",
                    result.exitCode(), result.timedOut(), result.durationMs(),
                    result.output() == null ? 0 : result.output().length());
            return result;
        } catch (Exception e) {
            long durationMs = elapsedMs(startNanos);
            log.error("技能沙箱执行失败(耗时 {}ms): {}", durationMs, e.getMessage(), e);
            return SandboxExecResult.failure("沙箱执行失败: " + e.getMessage(), durationMs);
        } finally {
            killQuietly(sandbox);
            concurrency.release();
        }
    }

    // ===== 内部步骤 =====

    /** 创建沙箱: 禁网 + 资源配额 + 存活超时 */
    private Sandbox createSandbox() {
        return createSandbox(config.getPythonImage(), config.getTimeoutSeconds());
    }

    private Sandbox createSandbox(String image, int timeoutSeconds) {
        return createSandbox(image, timeoutSeconds, timeoutSeconds);
    }

    private Sandbox createSandbox(String image, int timeoutSeconds, int execBudgetSeconds) {
        Sandbox.Builder builder = Sandbox.builder()
                .connectionConfig(connectionConfig(execBudgetSeconds))
                .image(image)
                .resource(Map.of("cpu", config.getCpus(), "memory", config.getMemory()))
                // 存活超时: 服务端到期自动终止, 作为异常场景下容器泄漏的兜底
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .readyTimeout(Duration.ofSeconds(config.getReadyTimeoutSeconds()));
        if (config.isNetworkDisabled()) {
            builder.networkPolicy(NetworkPolicy.builder()
                    .defaultAction(NetworkPolicy.DefaultAction.DENY)
                    .build());
        }
        return builder.build();
    }

    /** 以文件方式投递代码: 避免 python -c 的引号/换行转义问题 */
    private void writeCode(Sandbox sandbox, String code) {
        sandbox.files().write(List.of(WriteEntry.builder()
                .path(CODE_PATH)
                .data(code)
                .mode(CODE_FILE_MODE)
                .build()));
    }

    /** 上传技能整包文本文件；保留相对目录结构，路径越界直接拒绝 */
    private void writeSkillFiles(Sandbox sandbox, Map<String, String> files) {
        List<WriteEntry> entries = new java.util.ArrayList<>();
        java.util.Set<String> dirs = new java.util.LinkedHashSet<>();
        dirs.add(SKILL_ROOT);
        if (files != null) {
            for (Map.Entry<String, String> en : files.entrySet()) {
                String rel = en.getKey() == null ? "" : en.getKey().replace('\\', '/');
                if (rel.isEmpty() || rel.startsWith("/") || rel.contains("..") || rel.contains(":")) {
                    throw new IllegalArgumentException("非法的技能文件路径: " + en.getKey());
                }
                entries.add(WriteEntry.builder()
                        .path(SKILL_ROOT + "/" + rel)
                        .data(en.getValue() == null ? "" : en.getValue())
                        .mode(CODE_FILE_MODE)
                        .build());
                int slash = rel.indexOf('/');
                while (slash > 0) {
                    dirs.add(SKILL_ROOT + "/" + rel.substring(0, slash));
                    slash = rel.indexOf('/', slash + 1);
                }
            }
        }
        if (entries.isEmpty()) return;
        // 显式建父目录：不同 execd 版本对 write 是否自动建目录行为不一致，别把脚本能否跑寄托在它身上
        sandbox.files().createDirectories(dirs.stream()
                .map(d -> WriteEntry.builder().path(d).mode(755).build())
                .toList());
        sandbox.files().write(entries);
    }

    /** 按 argv 直接执行(不经 shell 展开)；用于技能脚本的解释器 + 脚本 + 参数 */
    private Execution runArgv(Sandbox sandbox, List<String> argv, int timeoutSeconds) {
        RunCommandRequest request = RunCommandRequest.builder()
                .argv(argv)
                // 工作目录固定在技能包根目录，脚本内相对路径（如 references/x.md）与上传落点一致
                .workingDirectory(SKILL_ROOT)
                .timeout(Duration.ofSeconds(timeoutSeconds))
                .uid(SANDBOX_UID)
                .gid(SANDBOX_GID)
                .build();
        return sandbox.commands().run(request);
    }

    /** 执行代码: 单命令超时 + 非 root 身份; 有参数时走 argv(不经 shell), 否则沿用固定命令 */
    private Execution runCode(Sandbox sandbox, List<String> args) {
        RunCommandRequest.Builder builder = RunCommandRequest.builder()
                .timeout(Duration.ofSeconds(config.getExecutionTimeoutSeconds()))
                .uid(SANDBOX_UID)
                .gid(SANDBOX_GID);
        if (args == null || args.isEmpty()) {
            builder.command(RUN_COMMAND);
        } else {
            List<String> argv = new java.util.ArrayList<>(List.of("python", "-I", "-B", CODE_PATH));
            argv.addAll(args);
            builder.argv(argv);
        }
        return sandbox.commands().run(builder.build());
    }

    /** 把执行结果转换为统一结构(stdout 优先, stderr 追加在尾部) */
    private SandboxExecResult toResult(Execution execution, long durationMs, boolean timedOut) {
        StringBuilder output = new StringBuilder();
        if (execution.getLogs() != null) {
            appendMessages(output, execution.getLogs().getStdout());
            List<OutputMessage> stderr = execution.getLogs().getStderr();
            if (stderr != null && !stderr.isEmpty()) {
                output.append("[stderr]\n");
                appendMessages(output, stderr);
            }
        }
        ExecutionError error = execution.getError();
        if (error != null && (error.getValue() != null || error.getName() != null)) {
            output.append("[error] ").append(error.getName() == null ? "" : error.getName())
                    .append(": ").append(error.getValue() == null ? "" : error.getValue()).append('\n');
        }
        Integer exitCode = execution.getExitCode();
        // exitCode == null 表示未收到完成事件或错误值非数字退出码（如超时），与 OpenSandboxSessionFactory 的
        // 处理一致保守按非成功处理，绝不再把「没拿到退出码」当成正常结束。
        boolean ok = exitCode != null && exitCode == 0 && !timedOut;
        if (!ok && output.isEmpty()) {
            if (timedOut) output.append("(执行超时已终止，无输出)");
            else output.append("(退出码 ").append(exitCode).append(", 无输出)");
        }
        return new SandboxExecResult(output.toString(), exitCode, durationMs, ok, false, timedOut, null);
    }

    /** execd 超时表现形式不稳定（非数字错误值导致 exitCode 为 null，或 stderr/错误字段带 timeout），结合错误信息与耗时判定 */
    private static boolean isTimedOut(ExecutionError error, Integer exitCode, long execElapsedMs, int timeoutSeconds) {
        if (error != null) {
            String info = ((error.getName() == null ? "" : error.getName()) + " "
                    + (error.getValue() == null ? "" : error.getValue())).toLowerCase(Locale.ROOT);
            if (info.contains("timeout") || info.contains("timed out") || info.contains("timedout")) {
                return true;
            }
        }
        return exitCode == null && timeoutSeconds > 0 && execElapsedMs >= timeoutSeconds * 1000L;
    }

    private static void appendMessages(StringBuilder target, List<OutputMessage> messages) {
        if (messages == null) {
            return;
        }
        for (OutputMessage message : messages) {
            if (message != null && message.getText() != null) {
                target.append(message.getText()).append('\n');
            }
        }
    }

    /** 销毁沙箱: 失败仅告警(沙箱可能已被服务端超时自动回收) */
    private void killQuietly(Sandbox sandbox) {
        if (sandbox == null) {
            return;
        }
        try {
            sandbox.kill();
        } catch (Exception e) {
            log.warn("沙箱销毁失败(可能已被服务端超时回收): {}", e.getMessage());
        }
    }

    private ConnectionConfig connectionConfig(long execBudgetSeconds) {
        // HTTP 客户端读超时必须覆盖本次实际执行预算 + 就绪等待 + 冗余，避免自定义大超时被客户端提前掐断
        long timeoutSeconds = Math.max((long) config.getTimeoutSeconds(), execBudgetSeconds)
                + config.getReadyTimeoutSeconds()
                + CONNECTION_TIMEOUT_MARGIN_SECONDS;
        return ConnectionConfig.builder()
                .apiKey(config.getApiKey())
                .domain(config.getDomain())
                .protocol(config.getProtocol())
                .requestTimeout(Duration.ofSeconds(timeoutSeconds))
                // 客户端与沙箱不在同一 docker bridge 网络, 无法直连沙箱内网 IP(实测健康检查必超时),
                // 必须由 Server 代理转发(useServerProxy)。切勿去掉, 除非客户端与沙箱网络直通。
                .useServerProxy(config.isUseServerProxy())
                .build();
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}
