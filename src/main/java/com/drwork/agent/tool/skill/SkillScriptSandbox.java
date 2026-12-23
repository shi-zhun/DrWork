package com.drwork.agent.tool.skill;

import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.config.ToolsProperties;
import com.drwork.agent.skill.SkillProperties;
import com.drwork.agent.tool.sandbox.OpenSandboxService;
import com.drwork.agent.workspace.WorkspaceProperties;
import com.drwork.agent.workspace.sandbox.ContainerExecutor;
import com.drwork.agent.workspace.sandbox.SandboxExecutor;
import com.drwork.agent.workspace.sandbox.SandboxSessionFactory;
import com.drwork.agent.workspace.sandbox.SandboxUnavailableException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * 技能脚本的 OS 隔离执行器 (V4.1) —— <b>唯一出口</b>，绝不退回宿主进程。
 * <p>
 * <b>两种运行位置都走容器</b>：
 * <ol>
 *   <li><b>绑定空间</b>: 复用工作区容器后端({@link ContainerExecutor})，空间根 bind mount 到
 *       {@code /workspace}，脚本在容器内以非 root + 禁网 + 资源配额执行，可读写空间文件；
 *       容器不可用直接报错，不降级宿主。</li>
 *   <li><b>未绑定空间</b>: 走 {@link OpenSandboxService} 一次性容器，上传技能整包文本文件到
 *       {@code /tmp/drwork-skill} 后按解释器执行，容器执行完销毁，无宿主文件访问。</li>
 * </ol>
 * <p>
 * 为什么不能像早期版本那样"绑定空间时在本机空间目录直接跑": 那等于把外部技能包里的脚本
 * 直接交给宿主进程执行；即使有审批门，也无法约束脚本读宿主其它路径/起子进程/访问网络。
 * 这里把隔离放到 OS 容器层，审批门与空间授权继续保留在 {@link SkillRunTool}。
 */
@Slf4j
@Component
public class SkillScriptSandbox {

    /** 隔离执行结果；{@code message} 非空表示未真正执行(不可用/并发拒绝/启动失败) */
    public record ScriptResult(String output, int exitCode, boolean timedOut,
                               long durationMs, boolean ok, String message) {
        static ScriptResult failure(String message) {
            return new ScriptResult(null, -1, false, 0, false, message);
        }
    }

    private final OpenSandboxService sandboxService;
    private final ToolsProperties toolsProperties;
    private final SkillProperties skillProperties;
    private final ContainerExecutor workspaceExecutor;

    public SkillScriptSandbox(OpenSandboxService sandboxService, ToolsProperties toolsProperties,
                              SkillProperties skillProperties, WorkspaceProperties workspaceProperties,
                              SandboxSessionFactory sessionFactory) {
        this.sandboxService = sandboxService;
        this.toolsProperties = toolsProperties;
        this.skillProperties = skillProperties;
        // 始终构造容器执行器，不受 agent.workspace.exec.backend=host 影响：技能脚本必须 OS 隔离
        this.workspaceExecutor = new ContainerExecutor(sessionFactory, workspaceProperties.getExec().getContainer());
    }

    /**
     * 在挂载了空间根的隔离容器里执行脚本命令（命令已由调用方拼好并做 shell 转义）。
     *
     * @param workspaceRoot 空间根(宿主绝对路径)，容器内挂载为 /workspace
     * @param command       容器内 shell 命令（相对空间根路径）
     */
    public ScriptResult executeInWorkspace(Path workspaceRoot, String command, int timeoutSeconds) {
        try {
            SandboxExecutor.ExecOutcome out = workspaceExecutor.exec(workspaceRoot, command, timeoutSeconds);
            String text = out.output() == null ? "" : new String(out.output(), StandardCharsets.UTF_8);
            return new ScriptResult(text, out.exitCode(), out.timedOut(), out.durationMs(),
                    out.exitCode() == 0, null);
        } catch (SandboxUnavailableException e) {
            log.warn("技能脚本隔离容器不可用: {}", e.getMessage());
            return ScriptResult.failure("技能脚本必须在隔离容器中执行，但容器后端不可用: " + e.getMessage());
        } catch (BusinessException e) {
            return ScriptResult.failure(e.getMessage());
        } catch (Exception e) {
            log.error("技能脚本容器执行失败: {}", e.getMessage(), e);
            return ScriptResult.failure("隔离容器执行失败: " + e.getMessage());
        }
    }

    /**
     * 未绑定空间：一次性容器内执行（禁网/非 root/配额/超时/并发闸）。
     * 整包文本文件上传到容器内临时目录，脚本按相对路径引用 references/assets 也保持结构。
     */
    public ScriptResult executeIsolated(Map<String, String> files, String scriptPath,
                                        List<String> interpreter, List<String> args, int timeoutSeconds) {
        if (!toolsProperties.getSandbox().isEnabled()) {
            return ScriptResult.failure("代码执行沙箱未启用");
        }
        OpenSandboxService.SandboxExecResult result = sandboxService.executeSkill(
                files, scriptPath, interpreter, args, skillProperties.getScriptImage(), timeoutSeconds);
        if (result.rejected()) {
            return ScriptResult.failure(result.message());
        }
        return new ScriptResult(result.output(), result.exitCode() == null ? -1 : result.exitCode(),
                result.timedOut(), result.durationMs(), result.ok() && !result.timedOut(), result.message());
    }
}
