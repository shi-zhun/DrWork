package com.drwork.agent.common.util;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 子进程环境白名单：Windows 键名大小写不固定（Path/ComSpec），必须大小写不敏感匹配。 */
class ProcessEnvAllowlistTest {

    @Test
    void windowsMixedCasePathAndComSpecAreKept() {
        Map<String, String> env = new LinkedHashMap<>();
        env.put("Path", "D:\\program\\app\\Git\\cmd;C:\\Windows\\system32");
        env.put("ComSpec", "C:\\WINDOWS\\system32\\cmd.exe");
        env.put("TEMP", "C:\\Temp");
        env.put("JWT_SECRET", "must-not-leak");
        env.put("MODEL_API_KEY_SECRET", "must-not-leak-2");
        env.put("DEEPSEEK_API_KEY", "sk-xxx");

        Map<String, String> out = ProcessEnvAllowlist.filtered(env);

        assertEquals("D:\\program\\app\\Git\\cmd;C:\\Windows\\system32", out.get("Path"));
        assertEquals("C:\\WINDOWS\\system32\\cmd.exe", out.get("ComSpec"));
        assertEquals("C:\\Temp", out.get("TEMP"));
        assertFalse(out.containsKey("JWT_SECRET"));
        assertFalse(out.containsKey("MODEL_API_KEY_SECRET"));
        assertFalse(out.containsKey("DEEPSEEK_API_KEY"));
    }

    @Test
    void uppercaseAndUnixNamesStillMatch() {
        Map<String, String> env = new LinkedHashMap<>();
        env.put("PATH", "/usr/bin:/bin");
        env.put("HOME", "/home/u");
        env.put("LANG", "C.UTF-8");
        env.put("SOME_OTHER", "x");

        Map<String, String> out = ProcessEnvAllowlist.filtered(env);

        assertEquals("/usr/bin:/bin", out.get("PATH"));
        assertEquals("/home/u", out.get("HOME"));
        assertEquals("C.UTF-8", out.get("LANG"));
        assertFalse(out.containsKey("SOME_OTHER"));
    }

    @Test
    void realEnvironmentKeepsPathForChildProcess() {
        // 当前 JVM 若能读到 Path/PATH，就必须出现在过滤结果里（否则子进程 cmd 找不到 git/npm）
        Map<String, String> out = ProcessEnvAllowlist.filtered();
        boolean hasPath = out.keySet().stream().anyMatch(k -> k.equalsIgnoreCase("PATH"));
        if (System.getenv().keySet().stream().anyMatch(k -> k.equalsIgnoreCase("PATH"))) {
            assertTrue(hasPath, "过滤后必须保留 PATH/Path");
        }
    }
}
