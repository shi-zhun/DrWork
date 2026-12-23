package com.drwork.agent.skill.market;

import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.dto.SkillDtos;
import com.drwork.agent.dto.SkillMarketDtos;
import com.drwork.agent.skill.SkillProperties;
import com.drwork.agent.skill.SkillService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 技能市场整包引入 (V4.1) —— 下载上游 zip → 先验包并改写本地 name → importExtracted 落盘。
 * <p>
 * 返回 null 表示应降级为元数据骨架（原因已写入 warnings）。降级只发生在「落盘前」：
 * 网络/上游下载失败或未启用下载、以及验包阶段的包格式/包结构校验失败；
 * 落盘阶段（同名冲突 409、内置保护 BUILTIN_SKILL_IMMUTABLE、写盘失败等）一律原样抛出，
 * 绝不吞成骨架成功绕开覆盖确认或掩盖写盘故障。
 * <p>
 * 落盘名称对齐请求传入的 {@code name}（改写 SKILL.md frontmatter 的 name 键，保留其余 frontmatter
 * 与正文原样），使落盘目录与 {@code isInstalled}/{@code markInstalled} 的查询口径一致，
 * 也避免按 zip 内自带 name 误覆盖用户本地另一个同名技能。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SkillMarketWholePackageImporter {

    private static final String SKILL_MD = "SKILL.md";
    private static final int BUF_SIZE = 8192;
    private static final Pattern DELIMITER_LINE = Pattern.compile("(?m)^---[ \\t]*\\r?$");

    /** 下载阶段允许降级为骨架的上游/网络类 errorCode 白名单（且要求 HTTP code >= 500） */
    private static final Set<String> DOWNLOAD_FALLBACK_CODES = Set.of(
            "SKILL_HUB_DOWNLOAD_DISABLED",    // 503 整包下载未启用
            "SKILL_HUB_DOWNLOAD",             // 502 上游非 2xx / 下载失败
            "SKILL_HUB_DOWNLOAD_EMPTY",       // 502 空包响应
            "SKILL_HUB_DOWNLOAD_UNREACHABLE", // 504 网络不可达
            "SKILL_HUB_DOWNLOAD_TIMEOUT",     // 504 下载超时
            "SKILL_HUB_DOWNLOAD_REDIRECT"     // 502 重定向次数过多或非法/内网跳转被拦截
    );

    private final SkillHubProperties props;
    private final SkillHubClient client;
    private final SkillService skillService;
    private final SkillProperties skillProps;

    /**
     * 尝试整包引入。
     *
     * @param sourceRef 上游血缘（如 {@code skillhub:@ns/slug}）
     * @return 成功时的引入结果；返回 null 表示已写入降级告警，调用方应走骨架路径
     */
    public SkillMarketDtos.InstallResult tryInstall(SkillMarketDtos.MarketSkillDetail d, boolean overwrite,
                                                    String name, String userId, String sourceRef,
                                                    List<String> warnings) {
        if (!props.isDownloadEnabled()) {
            warnings.add("技能市场整包下载未启用, 已降级为元数据骨架");
            return null;
        }
        byte[] zip;
        try {
            zip = client.downloadZip(d.getSlug(), d.getNamespace(), d.getVersion());
        } catch (BusinessException e) {
            // 只有网络不可达/超时/上游失败/未启用下载降级；超大包与参数权限类 400 直接上抛
            if (e.getCode() < 500 || !DOWNLOAD_FALLBACK_CODES.contains(e.getErrorCode())) throw e;
            return fallbackToSkeleton(d, warnings,
                    "自动下载技能包失败(" + e.getMessage() + "), 已降级为元数据骨架", e);
        }
        if (zip == null || zip.length == 0) {
            return fallbackToSkeleton(d, warnings, "自动下载技能包失败(空包), 已降级为元数据骨架", null);
        }

        // 阶段一：先验包（解压到临时目录、改写 name、parseDir 校验），此阶段绝不触碰用户技能目录
        Path temp = null;
        Path skillRoot;
        try {
            temp = Files.createTempDirectory("drwork-mkt-import-");
            skillRoot = prepareAndValidate(zip, name, temp);
        } catch (BusinessException e) {
            deleteQuietly(temp);
            if (e.getCode() >= 500) throw e;
            return fallbackToSkeleton(d, warnings,
                    "上游技能包无法导入(" + e.getMessage() + "), 已降级为元数据骨架", e);
        } catch (Exception e) {
            deleteQuietly(temp);
            return fallbackToSkeleton(d, warnings,
                    "上游技能包解析失败(" + e.getMessage() + "), 已降级为元数据骨架", e);
        }

        // 阶段二：正式落盘。任何异常（409 冲突、BUILTIN_SKILL_IMMUTABLE、500 写盘失败等）都直接上抛
        try {
            SkillDtos.ImportResult imported = skillService.importExtracted(skillRoot, overwrite, userId);
            skillService.markOrigin(imported.getName(), sourceRef);
            if (imported.getWarnings() != null) warnings.addAll(imported.getWarnings());
            return toResult(d, imported, userId, warnings);
        } finally {
            deleteQuietly(temp);
        }
    }

    private Path prepareAndValidate(byte[] zip, String expectedName, Path temp) throws IOException {
        extractZip(zip, temp);
        Path skillRoot = locateSkillRoot(temp);
        if (expectedName != null && !expectedName.isBlank()) {
            rewriteSkillName(skillRoot.resolve(SKILL_MD), expectedName.trim());
        }
        // 只读校验 frontmatter / description / instructions / 资源限制，不写技能目录
        skillService.parseDir(skillRoot);
        return skillRoot;
    }

    private SkillMarketDtos.InstallResult fallbackToSkeleton(SkillMarketDtos.MarketSkillDetail d,
                                                             List<String> warnings, String reason,
                                                             Exception cause) {
        if (cause != null) {
            log.warn("技能市场整包未采用, 降级为骨架: slug={}, error={}", d.getSlug(), cause.getMessage());
        }
        warnings.add(reason);
        return null;
    }

    /** 把 SKILL.md frontmatter 的 name 改为期望的本地标识，其余 frontmatter 键与正文原样保留 */
    private static void rewriteSkillName(Path skillMd, String expectedName) throws IOException {
        String markdown = Files.readString(skillMd, StandardCharsets.UTF_8);
        Matcher m = DELIMITER_LINE.matcher(markdown);
        if (!m.find() || !markdown.substring(0, m.start()).isBlank()) {
            throw invalidFormat("SKILL.md 必须以 YAML frontmatter 起始");
        }
        int openEnd = m.end();
        if (!m.find()) {
            throw invalidFormat("SKILL.md frontmatter 未闭合");
        }
        String yamlText = markdown.substring(openEnd, m.start());
        String body = markdown.substring(m.end());
        Map<String, Object> meta = new LinkedHashMap<>();
        try {
            Object loaded = new Yaml(new SafeConstructor(new LoaderOptions())).load(yamlText);
            if (loaded != null) {
                if (!(loaded instanceof Map<?, ?> raw)) {
                    throw invalidFormat("SKILL.md frontmatter 必须是 key: value 映射");
                }
                raw.forEach((k, v) -> meta.put(String.valueOf(k), v));
            }
            meta.put("name", expectedName);
            String dumped = new Yaml().dump(meta);
            if (!dumped.endsWith("\n")) dumped = dumped + "\n";
            Files.writeString(skillMd, "---\n" + dumped + "---" + body, StandardCharsets.UTF_8);
        } catch (BusinessException e) {
            throw e;
        } catch (RuntimeException e) {
            throw invalidFormat("SKILL.md frontmatter 解析失败: " + e.getMessage());
        }
    }

    private static BusinessException invalidFormat(String message) {
        return new BusinessException(400, message, "SKILL_FORMAT_INVALID");
    }

    /** 解压 zip 到临时目录：与 SkillPackageService 同口径的路径穿越、条目数与大小上限校验 */
    private void extractZip(byte[] zipBytes, Path temp) throws IOException {
        int entries = 0;
        long total = 0;
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                String path = normalizeEntryName(entry.getName());
                if (path.isEmpty()) continue;
                if (++entries > skillProps.getMaxPackageEntries()) {
                    throw new BusinessException(400, "技能包条目过多 (上限 " + skillProps.getMaxPackageEntries() + ")",
                            "SKILL_PACKAGE_TOO_LARGE");
                }
                Path target = temp.resolve(path).normalize();
                if (!target.startsWith(temp)) {
                    throw new BusinessException(400, "非法的技能包路径: " + entry.getName(), "SKILL_PACKAGE_INVALID");
                }
                if (entry.isDirectory() || path.endsWith("/")) {
                    Files.createDirectories(target);
                    continue;
                }
                if (target.getParent() != null) Files.createDirectories(target.getParent());
                total = copyEntry(zis, target, total);
            }
        }
    }

    private long copyEntry(InputStream in, Path target, long total) throws IOException {
        long size = 0;
        try (OutputStream out = Files.newOutputStream(target,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)) {
            byte[] buf = new byte[BUF_SIZE];
            int read;
            while ((read = in.read(buf)) != -1) {
                size += read;
                if (size > skillProps.getMaxPackageFileBytes()
                        || total + read > skillProps.getMaxPackageTotalBytes()) {
                    Files.deleteIfExists(target);
                    throw new BusinessException(400, "技能包解压后体积超过上限",
                            "SKILL_PACKAGE_TOO_LARGE");
                }
                out.write(buf, 0, read);
            }
        }
        return total + size;
    }

    private static String normalizeEntryName(String raw) {
        String name = raw == null ? "" : raw.trim().replace('\\', '/');
        while (name.startsWith("./")) name = name.substring(2);
        if (name.isEmpty()) return "";
        if (name.startsWith("/") || name.contains(":") || name.indexOf('\0') >= 0) {
            throw new BusinessException(400, "非法的技能包路径: " + raw, "SKILL_PACKAGE_INVALID");
        }
        for (String segment : name.split("/")) {
            if (segment.equals("..")) {
                throw new BusinessException(400, "非法的技能包路径: " + raw, "SKILL_PACKAGE_INVALID");
            }
        }
        return name;
    }

    /** 定位 SKILL.md：允许根目录直接放，或压缩包只包了一层目录 */
    private static Path locateSkillRoot(Path temp) throws IOException {
        if (Files.isRegularFile(temp.resolve(SKILL_MD))) return temp;
        try (Stream<Path> children = Files.list(temp)) {
            List<Path> dirs = children.filter(Files::isDirectory).toList();
            if (dirs.size() == 1 && Files.isRegularFile(dirs.get(0).resolve(SKILL_MD))) {
                return dirs.get(0);
            }
        }
        throw new BusinessException(400, "技能包内缺少 SKILL.md（压缩包根目录或唯一子目录下应有 SKILL.md）",
                "SKILL_PACKAGE_INVALID");
    }

    private static void deleteQuietly(Path dir) {
        if (dir == null) return;
        try (Stream<Path> paths = Files.walk(dir)) {
            for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        } catch (IOException e) {
            log.warn("导入临时目录清理失败: {} ({})", dir, e.getMessage());
        }
    }

    private SkillMarketDtos.InstallResult toResult(SkillMarketDtos.MarketSkillDetail d,
                                                   SkillDtos.ImportResult imported, String userId,
                                                   List<String> warnings) {
        String actualName = imported.getName();
        boolean securityOk = "benign".equalsIgnoreCase(d.getSecurityStatus());
        if (!securityOk) {
            skillService.setEnabled(actualName, false, userId, false);
            warnings.add("来源站安全扫描结论非 benign 或暂无结论, 已以停用状态导入, 确认后请手工启用");
        }
        SkillDtos.SkillView view = skillService.get(actualName, userId, false);
        boolean enabled = view.isEnabled();
        SkillMarketDtos.InstallResult result = new SkillMarketDtos.InstallResult();
        result.setId(imported.getId());
        result.setName(actualName);
        result.setAction(imported.getAction());
        result.setEnabled(enabled);
        result.setInstructionsPending(false);
        result.setSourceUrl(SkillMarketService.sanitizeExternalUrl(d.getSourceUrl()));
        result.setWarnings(warnings);
        log.info("技能市场整包引入: {} ({}) action={}, enabled={}, user={}, 告警 {} 条",
                actualName, d.getCanonicalName(), imported.getAction(), enabled, userId, warnings.size());
        return result;
    }
}
