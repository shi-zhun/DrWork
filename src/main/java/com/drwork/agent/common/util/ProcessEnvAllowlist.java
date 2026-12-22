package com.drwork.agent.common.util;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 子进程环境变量白名单: 只放行"进程跑起来必需的系统类变量", 应用密钥类(JWT_SECRET /
 * MODEL_API_KEY_SECRET 等)一律不带。
 * <p>
 * 背景: 宿主命令后端与 MCP stdio 子进程都由 {@code ProcessBuilder} 启动, 不清理环境时
 * 子进程继承应用进程的全部环境变量 —— 被注入的脚本一条 {@code printenv} 就能把部署密钥
 * 整体导出回灌给模型。白名单按"工具链必需"列举: PATH 的定位按名、HOME/APPDATA 类是工具缓存目录、
 * JAVA_HOME 给 mvn 脚本用。这些变量的值是路径/语言设置, 不是凭据。
 * 命令真需要某个业务变量时, 由部署方在命令本身里显式传(那是部署方自己的选择, 不经本机环境透传)。
 */
public final class ProcessEnvAllowlist {

    private static final Set<String> ALLOWED = Set.of(
            "PATH", "PATHEXT", "HOME", "USERPROFILE", "HOMEDRIVE", "HOMEPATH",
            "APPDATA", "LOCALAPPDATA", "TEMP", "TMP", "TMPDIR",
            "SystemRoot", "windir", "COMSPEC", "SHELL", "TERM",
            "LANG", "LC_ALL", "TZ", "USER", "LOGNAME", "OS",
            "PROCESSOR_ARCHITECTURE", "NUMBER_OF_PROCESSORS",
            "JAVA_HOME");

    private ProcessEnvAllowlist() {
    }

    /** 从当前进程环境里按白名单挑出子进程该带的一份 */
    public static Map<String, String> filtered() {
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : System.getenv().entrySet()) {
            if (ALLOWED.contains(e.getKey())) {
                out.put(e.getKey(), e.getValue());
            }
        }
        return out;
    }
}
