package com.drwork.agent.tool.skill;

import com.drwork.agent.audit.AuditService;
import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.config.ToolsProperties;
import com.drwork.agent.entity.WorkspaceEntity;
import com.drwork.agent.skill.SkillProperties;
import com.drwork.agent.skill.SkillService;
import com.drwork.agent.tool.AbstractTool;
import com.drwork.agent.tool.ToolInfo;
import com.drwork.agent.tool.sandbox.CodeGuard;
import com.drwork.agent.tool.sandbox.SandboxContextHolder;
import com.drwork.agent.workspace.ExecApprovalGate;
import com.drwork.agent.workspace.ExecApprovalHolder;
import com.drwork.agent.workspace.PlanMode;
import com.drwork.agent.workspace.WorkspaceAccess;
import com.drwork.agent.workspace.WorkspaceCapability;
import com.drwork.agent.workspace.WorkspaceContextResolver;
import com.drwork.agent.workspace.WorkspaceExecGuard;
import com.drwork.agent.workspace.WorkspaceExecService;
import com.drwork.agent.workspace.WorkspaceIntent;
import com.drwork.agent.workspace.WorkspacePathResolver;
import com.drwork.agent.workspace.WorkspaceProperties;
import dev.langchain4j.model.chat.request.json.JsonArraySchema;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.request.json.JsonStringSchema;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 技能脚本执行工具 (V4.1) —— 运行技能自带的 {@code scripts/*}（后缀不限于 Python）。
 * <p>
 * <b>OS 隔离是硬约束</b>：脚本永远在隔离容器里执行，绝不在宿主直接起进程。
 * <ul>
 *   <li><b>绑定空间</b>: 复制技能资源到空间内临时目录 {@code .drworkl/skill-run/<name>/<id>/}，
 *       通过容器后端把空间根挂载进容器执行；受空间授权档位、执行开关、审批门与审计约束，
 *       但命令本身不在宿主运行（容器不可用直接失败，不降级宿主）。</li>
 *   <li><b>未绑定空间</b>: 走 opensandbox 一次性容器（禁网/非 root/配额/超时/并发闸），
 *       整包文本文件上传到容器内临时目录，无宿主文件访问。</li>
 * </ul>
 * <p>
 * <b>为什么命令只用 shell 单引号转义</b>: 容器后端把命令写成 {@code sh} 脚本执行，
 * 解释器前缀、脚本路径与参数都必须安全引用，避免模型传入的参数被当成 shell 语法；
 * 命令的哈希确定（含技能名/脚本路径/脚本内容/参数），使审批凭证在"批准 → 下一轮重跑"间稳定匹配。
 */
@Slf4j
@Component
public class SkillRunTool extends AbstractTool {

    /** 工具名（平台机制工具，不受 Agent 白名单限制，与 skill_load 同口径） */
    public static final String NAME = "skill_run";

    private static final String AUDIT_ACTION = "skill_run";
    private static final int SNIPPET_MAX_LEN = 200;
    private static final int HASH_MAX_LEN = 16;
    /** 单次调用参数上限：防止用超长参数把命令行撑爆 */
    private static final int MAX_ARGS = 20;
    private static final int MAX_ARGS_TOTAL_CHARS = 8000;
    /** 空间内临时运行目录（执行完清理） */
    private static final String RUN_DIR = ".drworkl/skill-run";

    private final SkillService skillService;
    private final SkillProperties skillProperties;
    private final ToolsProperties toolsProperties;
    private final SkillScriptSandbox scriptSandbox;
    private final AuditService auditService;
    private final WorkspaceContextResolver workspaceContextResolver;
    private final WorkspaceProperties workspaceProperties;
    private final WorkspacePathResolver workspacePathResolver;

    public SkillRunTool(SkillService skillService, SkillProperties skillProperties,
                        ToolsProperties toolsProperties, SkillScriptSandbox scriptSandbox,
                        AuditService auditService, WorkspaceContextResolver workspaceContextResolver,
                        WorkspaceProperties workspaceProperties, WorkspacePathResolver workspacePathResolver) {
        this.skillService = skillService;
        this.skillProperties = skillProperties;
        this.toolsProperties = toolsProperties;
        this.scriptSandbox = scriptSandbox;
        this.auditService = auditService;
        this.workspaceContextResolver = workspaceContextResolver;
        this.workspaceProperties = workspaceProperties;
        this.workspacePathResolver = workspacePathResolver;
    }

    @Override
    public String getName() {
        return NAME;
    }

    @Override
    public String getDescription() {
        return "运行某个技能自带的脚本（scripts/ 目录下，后缀不限于 Python）。\n" +
                "\n" +
                "【何时调用】\n" +
                "- 技能正文里明确让你运行 scripts/xxx（例如格式转换、数据清洗、统计）时\n" +
                "- 调用前应先 skill_load 读取技能正文，确认脚本路径与参数\n" +
                "\n" +
                "【运行位置（始终 OS 隔离）】\n" +
                "- 绑定空间：技能资源复制到空间内临时目录，在挂载空间根的隔离容器里执行；\n" +
                "  可读写空间内文件，受空间授权档位、执行开关、命令审批与审计约束\n" +
                "- 未绑定空间：在一次性隔离容器执行（无网络、非 root、无宿主文件访问），只能靠 args 与 print\n" +
                "- 容器不可用时直接失败，不会退回宿主执行\n" +
                "\n" +
                "【限制】\n" +
                "- 只支持技能 scripts/ 下的脚本；后缀需在 agent.skill.script-interpreters 配置解释器（默认 py/js/mjs/cjs/sh/bash）\n" +
                "- 空间模式下可能先请用户批准（与 workspace_exec 同一审批门）";
    }

    @Override
    public JsonObjectSchema getParameters() {
        return JsonObjectSchema.builder()
                .addProperty("name", JsonStringSchema.builder()
                        .description("技能标识（逐字取自「可用技能」清单）").build())
                .addProperty("script", JsonStringSchema.builder()
                        .description("技能内脚本路径，如 scripts/foo.py 或 scripts/run.mjs（必须在 scripts/ 下）").build())
                .addProperty("args", JsonArraySchema.builder()
                        .items(JsonStringSchema.builder().description("命令行参数（可选）").build())
                        .description("传给脚本的命令行参数列表（可选，不经 shell 解析）").build())
                .required(List.of("name", "script"))
                .build();
    }

    @Override
    public String execute(Map<String, Object> params) {
        String name = getString(params, "name");
        String script = getString(params, "script");
        if (name == null || name.isBlank() || script == null || script.isBlank()) {
            return "请提供技能标识(name)与脚本路径(script)";
        }
        String skillName = name.trim();
        String scriptPath;
        String code;
        try {
            scriptPath = skillService.normalizeScriptPath(script.trim());
            code = skillService.loadScript(skillName, scriptPath);
        } catch (BusinessException e) {
            return e.getMessage();
        }
        List<String> interpreter = skillProperties.interpreterFor(scriptPath);
        if (interpreter.isEmpty()) {
            String ext = SkillProperties.extensionOf(scriptPath);
            return "不支持的脚本后缀: " + (ext.isEmpty() ? "(无后缀)" : "." + ext)
                    + "；请在 agent.skill.script-interpreters 中配置对应解释器";
        }
        if (code.length() > skillProperties.getMaxScriptChars()) {
            return "脚本长度超限(" + code.length() + " 字符 > 上限 " + skillProperties.getMaxScriptChars() + " 字符)";
        }
        List<String> args = resolveArgs(params);
        if (args == null) {
            return "参数 args 不合法（需为字符串数组、不超过 " + MAX_ARGS + " 个且总长 ≤ " + MAX_ARGS_TOTAL_CHARS + "）";
        }

        WorkspaceEntity workspace = workspaceContextResolver.currentOrNull();
        if (workspace != null) {
            return executeInWorkspace(workspace, skillName, scriptPath, code, interpreter, args);
        }
        return executeIsolated(skillName, scriptPath, code, interpreter, args);
    }

    // ===== 空间模式：容器挂载空间根执行（OS 隔离，不降级宿主） =====

    private String executeInWorkspace(WorkspaceEntity workspace, String name, String script,
                                      String code, List<String> interpreter, List<String> args) {
        String denied = workspaceGate(workspace);
        if (denied != null) return denied;
        String language = languageOf(script);
        String rejectReason = CodeGuard.check(language, code);
        if (rejectReason != null) {
            log.warn("技能脚本被静态审查拒绝: skill={}, script={}, reason={}", name, script, rejectReason);
            recordAudit(name, script, code, language, "container", null, rejectReason);
            return "脚本被安全策略拒绝: " + rejectReason;
        }
        WorkspaceProperties.ExecConfig config = workspaceProperties.getExec();
        String id = scriptId(name, script, code, args);
        String relDir = RUN_DIR + "/" + name + "/" + id;
        String command = buildCommand(relDir + "/" + script, interpreter, args);
        int timeout = effectiveTimeout(config);

        // 命令长度与破坏性守卫与 WorkspaceExecService 同源：命中则不执行（也不写临时文件）
        if (command.length() > config.getMaxCommandChars()) {
            return "命令过长(" + command.length() + " 字符 > 上限 " + config.getMaxCommandChars() + ")";
        }
        String guardDenied = WorkspaceExecGuard.rejection(command, config.getDenyPatterns());
        if (guardDenied != null) {
            log.warn("技能脚本命令被守卫拒绝: skill={}, reason={}", name, guardDenied);
            recordAudit(name, script, code, language, "container", null, guardDenied);
            return "命令被安全策略拒绝: " + guardDenied;
        }

        Path dir = null;
        try {
            dir = workspacePathResolver.resolve(workspace, relDir, WorkspaceIntent.WRITE);
            // 审批门与 WorkspaceExecTool / WorkspaceExecService 同源：先问人、再执行；凭证一次性
            boolean needApproval = ExecApprovalGate.requiresApproval(
                    config.isRequireApproval(), !Boolean.FALSE.equals(workspace.getExecRequireApproval()));
            if (needApproval) {
                if (ExecApprovalHolder.deniedFor(command, workspace.getRootPath())) {
                    return ExecApprovalGate.deniedResult(command.strip());
                }
                // 真正执行前消费凭证（取走即失效），防止同一批准被模型重放执行多次
                if (!ExecApprovalHolder.consumePresented(command, workspace.getRootPath())) {
                    return approvalNeeded(command, name, script, args, code, workspace.getRootPath(), timeout);
                }
            }

            writeSkillFiles(dir, skillService.resourcesOf(name));
            SkillScriptSandbox.ScriptResult result = scriptSandbox.executeInWorkspace(
                    Paths.get(workspace.getRootPath()), command, timeout);
            recordAudit(name, script, code, language, "container", result, null);
            return formatResult(command, result, timeout, toolsProperties.getSandbox().getMaxOutputLength());
        } catch (BusinessException e) {
            return "操作失败: " + e.getMessage();
        } catch (IOException e) {
            return "写入技能临时文件失败: " + e.getMessage();
        } finally {
            cleanup(dir);
        }
    }

    private int effectiveTimeout(WorkspaceProperties.ExecConfig config) {
        int scriptTimeout = skillProperties.getScriptTimeoutSeconds();
        int maxTimeout = config.getMaxTimeoutSeconds();
        return maxTimeout > 0 ? Math.min(scriptTimeout, maxTimeout) : scriptTimeout;
    }

    private static String approvalNeeded(String command, String name, String script, List<String> args,
                                         String code, String rootPath, int timeout) {
        String token = ExecApprovalGate.issueToken(command, rootPath);
        Map<String, Object> extra = new LinkedHashMap<>();
        extra.put("skill", name);
        extra.put("script", script);
        extra.put("args", args);
        extra.put("scriptPreview", snippet(code));
        return ExecApprovalGate.neededResult(command.strip(), token, rootPath, timeout, extra);
    }

    /** 空间级闸（与 WorkspaceExecService 同口径）：计划模式 / 部署开关 / 空间开关 / 可写档位 */
    private String workspaceGate(WorkspaceEntity workspace) {
        try {
            PlanMode.requireNotPlanning();
            WorkspaceProperties.ExecConfig config = workspaceProperties.getExec();
            if (!config.isEnabled()) {
                return "命令执行未启用(部署级 agent.workspace.exec.enabled=false), 当前部署不允许执行任何命令";
            }
            if (!Boolean.TRUE.equals(workspace.getExecEnabled())) {
                return "该空间未开启命令执行。需要构建/测试时, 请用户先在空间设置里打开「允许执行命令」";
            }
            if (WorkspaceCapability.of(workspace).access() == WorkspaceAccess.READ) {
                return "命令执行要求空间授权至少为可写档, 当前是只读档";
            }
            return null;
        } catch (BusinessException e) {
            return e.getMessage();
        }
    }

    // ===== 无空间模式：一次性隔离容器（纯计算） =====

    private String executeIsolated(String name, String script, String code,
                                   List<String> interpreter, List<String> args) {
        try {
            // 计划模式禁止执行任何脚本/命令（与 PlanMode 硬闸口径一致，工具内捕获返回文案不炸流）
            PlanMode.requireNotPlanning();
        } catch (BusinessException e) {
            return e.getMessage();
        }
        if (!toolsProperties.getSandbox().isEnabled()) {
            return "代码执行沙箱未启用";
        }
        String language = languageOf(script);
        String rejectReason = CodeGuard.check(language, code);
        if (rejectReason != null) {
            log.warn("技能脚本被静态审查拒绝: skill={}, script={}, reason={}", name, script, rejectReason);
            recordAudit(name, script, code, language, "container-isolated", null, rejectReason);
            return "脚本被安全策略拒绝: " + rejectReason;
        }
        try {
            Map<String, String> files = skillService.resourcesOf(name);
            int timeout = skillProperties.getScriptTimeoutSeconds();
            SkillScriptSandbox.ScriptResult result = scriptSandbox.executeIsolated(
                    files, script, interpreter, args, timeout);
            recordAudit(name, script, code, language, "container-isolated", result, null);
            String display = buildCommand(script, interpreter, args);
            return formatResult(display, result, timeout, toolsProperties.getSandbox().getMaxOutputLength());
        } catch (BusinessException e) {
            return e.getMessage();
        }
    }

    // ===== 内部辅助 =====

    private static String languageOf(String scriptPath) {
        String ext = SkillProperties.extensionOf(scriptPath);
        return "py".equals(ext) ? "python" : ext;
    }

    /** 拼容器内 shell 命令：解释器前缀 + 脚本路径 + 参数，全部单引号转义 */
    private static String buildCommand(String scriptPath, List<String> interpreter, List<String> args) {
        StringBuilder sb = new StringBuilder();
        for (String part : interpreter) sb.append(shellQuote(part)).append(' ');
        sb.append(shellQuote(scriptPath));
        for (String arg : args) sb.append(' ').append(shellQuote(arg));
        return sb.toString().trim();
    }

    private static String shellQuote(String value) {
        return "'" + (value == null ? "" : value.replace("'", "'\\''")) + "'";
    }

    private static String formatResult(String command, SkillScriptSandbox.ScriptResult r,
                                       int timeoutSeconds, int maxOutputChars) {
        if (r.message() != null && (r.output() == null || r.output().isEmpty())) {
            return "脚本执行失败: " + r.message();
        }
        String output = truncate(r.output(), maxOutputChars);
        WorkspaceExecService.ExecResult er = new WorkspaceExecService.ExecResult(
                output, r.exitCode(), r.timedOut(), false, r.durationMs(),
                timeoutSeconds, null, "container", null);
        return WorkspaceExecService.renderResult(command, er);
    }

    private static void writeSkillFiles(Path dir, Map<String, String> resources) throws IOException {
        for (Map.Entry<String, String> en : resources.entrySet()) {
            Path target = dir.resolve(en.getKey()).normalize();
            if (!target.startsWith(dir)) {
                throw new BusinessException(400, "非法的技能文件路径: " + en.getKey());
            }
            if (target.getParent() != null) Files.createDirectories(target.getParent());
            Files.writeString(target, en.getValue(), StandardCharsets.UTF_8);
        }
    }

    /**
     * 临时目录 ID：绑定脚本内容 + 参数 + 技能名/路径，使同一调用在"审批后下一轮重跑"时命令完全一致
     * （审批凭证按命令哈希匹配）；脚本内容或参数一变 ID 就变，必须重新审批。
     */
    private static String scriptId(String name, String script, String code, List<String> args) {
        String material = name + "\n" + script + "\n" + String.join("\0", args) + "\n" + code;
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(material.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash).substring(0, 16);
        } catch (NoSuchAlgorithmException e) {
            return "run";
        }
    }

    private static void cleanup(Path dir) {
        if (dir == null) return;
        try (var paths = Files.walk(dir)) {
            for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        } catch (Exception e) {
            log.warn("技能运行临时目录清理失败: {} ({})", dir, e.getMessage());
        }
    }

    private void recordAudit(String name, String script, String code, String language, String venue,
                             SkillScriptSandbox.ScriptResult result, String rejectReason) {
        try {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("skill", name);
            detail.put("script", script);
            detail.put("venue", venue);
            detail.put("language", language);
            detail.put("codeHash", sha256Prefix(code));
            detail.put("codeSnippet", snippet(code));
            if (rejectReason != null) {
                detail.put("rejected", true);
                detail.put("reason", rejectReason);
            } else if (result != null) {
                boolean rejected = result.message() != null && result.output() == null;
                detail.put("rejected", rejected);
                detail.put("ok", result.ok());
                detail.put("exitCode", result.exitCode());
                detail.put("timedOut", result.timedOut());
                detail.put("durationMs", result.durationMs());
                detail.put("outputLength", result.output() == null ? 0 : result.output().length());
                if (result.message() != null) detail.put("message", result.message());
            }
            auditService.record(AUDIT_ACTION, "session",
                    SandboxContextHolder.sessionId(), detail, SandboxContextHolder.userId());
        } catch (Exception e) {
            log.warn("技能脚本审计记录失败: {}", e.getMessage());
        }
    }

    @Override
    public ToolInfo executeWithInfo(Map<String, Object> params) {
        return ToolInfo.text(execute(params));
    }

    @Override
    public boolean untrustedOutput() {
        // 脚本输出与技能内容同源于外部技能包, 与文件/网页同属不可信输入, 需包 TOOL-DATA 边界
        return true;
    }

    private static List<String> resolveArgs(Map<String, Object> params) {
        Object raw = params.get("args");
        if (raw == null) return List.of();
        List<String> out = new ArrayList<>();
        int total = 0;
        if (!(raw instanceof List<?> list)) return List.of();
        if (list.size() > MAX_ARGS) return null;
        for (Object o : list) {
            String s = o == null ? "" : o.toString();
            if (s.indexOf('\0') >= 0) return null;
            total += s.length();
            if (total > MAX_ARGS_TOTAL_CHARS) return null;
            out.add(s);
        }
        return out;
    }

    private static String sha256Prefix(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash).substring(0, HASH_MAX_LEN);
        } catch (NoSuchAlgorithmException e) {
            return "unavailable";
        }
    }

    private static String snippet(String text) {
        if (text == null) return "";
        return text.length() <= SNIPPET_MAX_LEN ? text : text.substring(0, SNIPPET_MAX_LEN) + "...";
    }

    private static String truncate(String text, int maxLen) {
        if (text == null || text.isEmpty()) return "(无输出)";
        if (text.length() <= maxLen) return text;
        return text.substring(0, maxLen) + "\n...(输出过长已截断)";
    }
}
