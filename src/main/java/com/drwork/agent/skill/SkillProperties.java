package com.drwork.agent.skill;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 技能目录与发现的配置 (V4.1 重构)。
 * <p>
 * <b>为什么用三级目录而不是 DB</b>: 技能是用户直接编辑的 SKILL.md 文件,
 * 「改文件即生效」是核心诉求。DB 形态要求每次编辑都走接口, 且文件与表两处真相必然漂移。
 * <p>
 * <b>三级优先级</b>: 用户级 > 工作区级 > 内置级。内置级随发行包发布、运行时只读,
 * 不占用用户的可写目录; 工作区级随项目共享; 用户级跨工作区、同名时覆盖前两者。
 * <p>
 * 所有配置项都在 application.yml 里写明「为什么设这个值、代价是什么」。
 */
@Data
@ConfigurationProperties(prefix = "agent.skill")
public class SkillProperties {

    /** 内置技能目录(相对应用工作目录); 随发行包发布, 运行时只读 */
    private String builtinDir = "skills-builtin";

    /** 工作区级技能目录(相对工作区根目录, 经 WorkspacePathResolver 白名单) */
    private String workspaceRelDir = ".drworkl/skills";

    /** 用户级技能目录(相对当前 OS 用户 home) */
    private String userRelDir = ".drworkl/skills";

    /**
     * 发现结果缓存时长(秒)。
     * <p>
     * 5s 是「编辑后几秒内生效」与「高频对话不反复读盘」的折中; 写入后立即 invalidate,
     * 不等 TTL。不用 WatchService —— Windows 下目录监视行为与 macOS/Linux 不一致。
     */
    private int cacheTtlSeconds = 5;

    /** 单用户技能数上限(沿用 V3.1 口径) */
    private int maxSkillsPerUser = 100;

    /** 指令正文上限(字符); 超限应拆成技能 + 参考资源 */
    private int maxInstructionsChars = 100_000;

    /** 参考资源条目数上限 */
    private int maxResourceCount = 50;

    /** 单份参考资源上限(字符) */
    private int maxResourceChars = 64 * 1024;

    /** 参考资源总量上限(字符) */
    private int maxResourcesTotalChars = 512 * 1024;

    /** 加载内容返回给模型时的上限(字符), 超长显式截断标注 */
    private int maxLoadChars = 20_000;

    /**
     * 单个脚本大小上限(字符)，与参考资源同一口径。
     * <p>
     * 脚本只在隔离容器中执行（见 {@link #scriptImage} 与 {@code skill_run}），
     * 不在宿主直接跑；这里的上限只防超大文件拖垮读取与审计。
     */
    private int maxScriptChars = 64 * 1024;

    /**
     * 脚本后缀 → 解释器命令前缀。
     * <p>
     * 允许任意后缀的技能脚本进入包内（整包导入不按后缀过滤）；真正执行时按后缀查这张表。
     * 未配置的后缀仍可保存/展示，但 {@code skill_run} 会明确拒绝而不是猜解释器。
     * 默认覆盖 WorkBuddy 市场常见脚本：Python / Node / Shell。
     */
    private Map<String, List<String>> scriptInterpreters = defaultInterpreters();

    /**
     * 技能脚本隔离容器镜像。
     * <p>
     * 必须同时带 python3 / node / sh（由 {@code sandbox/tools/Dockerfile} 构建），
     * 因为脚本后缀不再限于 Python。未绑定空间时脚本上传到该镜像的一次性容器里执行；
     * 绑定空间时复用工作区容器后端的同一镜像并把空间根挂进容器。
     * 镜像不存在时直接失败，<b>绝不退回宿主执行</b>。
     */
    private String scriptImage = "dcdr-agent-sandbox-tools:1";

    /** 技能脚本单次执行超时(秒)，同时用于容器存活时间兜底 */
    private int scriptTimeoutSeconds = 60;

    /** 整包导入/导出：压缩包条目数上限（防解压炸弹与异常包） */
    private int maxPackageEntries = 500;

    /** 整包导入：单个文件解压后字节上限 */
    private long maxPackageFileBytes = 5L * 1024 * 1024;

    /** 整包导入：解压后总字节上限 */
    private long maxPackageTotalBytes = 20L * 1024 * 1024;

    /** 按脚本路径查解释器命令前缀；未配置返回空列表 */
    public List<String> interpreterFor(String scriptPath) {
        String ext = extensionOf(scriptPath);
        if (ext.isEmpty()) return List.of();
        List<String> cmd = scriptInterpreters == null ? null : scriptInterpreters.get(ext);
        return cmd == null ? List.of() : List.copyOf(cmd);
    }

    /** 取文件后缀(小写，不含点)；无后缀返回空串 */
    public static String extensionOf(String path) {
        if (path == null) return "";
        String name = path.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        int dot = name.lastIndexOf('.');
        return dot < 0 || dot == name.length() - 1 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static Map<String, List<String>> defaultInterpreters() {
        Map<String, List<String>> map = new LinkedHashMap<>();
        map.put("py", List.of("python3", "-B"));
        map.put("js", List.of("node"));
        map.put("mjs", List.of("node"));
        map.put("cjs", List.of("node"));
        map.put("sh", List.of("sh"));
        map.put("bash", List.of("bash"));
        return map;
    }
}
