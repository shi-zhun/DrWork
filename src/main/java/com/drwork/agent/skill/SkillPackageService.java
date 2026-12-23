package com.drwork.agent.skill;

import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.dto.SkillDtos;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * 技能包导入/导出 (V4.1 重构) —— 整包 ZIP 传输层。
 * <p>
 * <b>包格式</b>: 一个 zip，内容就是技能目录本身（根目录或唯一子目录下含 {@code SKILL.md}），
 * 原样保留 {@code references/}、{@code assets/}、{@code scripts/} 与其它附属文件。
 * 这与 WorkBuddy 市场安装一致：市场包会带脚本与多文件资源，单 JSON 文本包无法承载。
 * <p>
 * <b>导入语义</b>: 同名默认拒绝(409)，需覆盖必须显式 {@code overwrite=true}；
 * 旧 {@code dcdr-skill/v1} JSON 包不再作为对外导入格式（内部元数据骨架仍走
 * {@link #importPackage(SkillDtos.ImportRequest, String, boolean)}，并继续拒绝旧 schema）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SkillPackageService {

    private static final String SKILL_MD = "SKILL.md";
    /** 单次读取 zip 条目的缓冲区 */
    private static final int BUF_SIZE = 8192;

    private final SkillService skillService;
    private final SkillProperties props;

    // ===== 整包 ZIP 导入/导出 =====

    /** 导入整包 zip（默认启用；同名默认拒绝） */
    public SkillDtos.ImportResult importZip(byte[] zipBytes, boolean overwrite, String userId) {
        if (zipBytes == null || zipBytes.length == 0) {
            throw new BusinessException(400, "技能包为空: 请上传 .zip 文件", "SKILL_PACKAGE_EMPTY");
        }
        Path temp = null;
        try {
            temp = Files.createTempDirectory("drwork-skill-import-");
            extractZip(zipBytes, temp);
            Path skillRoot = locateSkillRoot(temp);
            return skillService.importExtracted(skillRoot, overwrite, userId);
        } catch (BusinessException e) {
            throw e;
        } catch (IOException e) {
            throw new BusinessException(400, "技能包解析失败: " + e.getMessage(), "SKILL_PACKAGE_INVALID");
        } finally {
            deleteQuietly(temp);
        }
    }

    /**
     * 导出整包 zip：打包技能目录内常规文件（跳过符号链接与链接目录，防目录外文件被打包）。
     * 边写边累计未压缩字节，超过 maxPackageTotalBytes 立即抛 400 中止，防超大技能撑爆内存。
     */
    public byte[] exportZip(String name, String userId, boolean isAdmin) {
        Path dir = skillService.dirOf(name);
        long[] totalBytes = {0L};
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            int entries = 0;
            try (ZipOutputStream zos = new ZipOutputStream(bos, StandardCharsets.UTF_8);
                 Stream<Path> files = Files.walk(dir)) {
                List<Path> regular = files.filter(f -> Files.isRegularFile(f, LinkOption.NOFOLLOW_LINKS)
                        && !Files.isSymbolicLink(f) && !hasSymlinkBetween(dir, f)).sorted().toList();
                for (Path file : regular) {
                    if (++entries > props.getMaxPackageEntries()) {
                        throw new BusinessException(400, "技能包条目过多 (上限 " + props.getMaxPackageEntries() + ")",
                                "SKILL_PACKAGE_TOO_LARGE");
                    }
                    String entryName = dir.relativize(file).toString().replace('\\', '/');
                    zos.putNextEntry(new ZipEntry(entryName));
                    try (InputStream in = Files.newInputStream(file)) {
                        byte[] buf = new byte[BUF_SIZE];
                        int read;
                        while ((read = in.read(buf)) != -1) {
                            totalBytes[0] += read;
                            if (totalBytes[0] > props.getMaxPackageTotalBytes()) {
                                throw new BusinessException(400, "技能包解压后总字节超限 (上限 "
                                        + props.getMaxPackageTotalBytes() + " 字节)，拒绝导出", "SKILL_PACKAGE_TOO_LARGE");
                            }
                            zos.write(buf, 0, read);
                        }
                    }
                    zos.closeEntry();
                }
            }
            return bos.toByteArray();
        } catch (BusinessException e) {
            throw e;
        } catch (IOException e) {
            throw new BusinessException(500, "导出技能包失败: " + e.getMessage(), "SKILL_PACKAGE_EXPORT_FAILED");
        }
    }

    private static boolean hasSymlinkBetween(Path base, Path file) {
        Path cur = file.getParent();
        while (cur != null && cur.startsWith(base)) {
            if (Files.isSymbolicLink(cur)) return true;
            if (cur.equals(base)) break;
            cur = cur.getParent();
        }
        return false;
    }

    /**
     * 解压 zip 到临时目录：路径穿越、条目数、单文件/总量上限逐项校验。
     * <p>
     * 这里的 {@code maxPackageFileBytes/maxPackageTotalBytes} 只是磁盘解压防爆层；
     * 脚本/文本的字符数与条目数安全上限在随后 {@code skillService.importExtracted} 落盘校验阶段执行。
     */
    private void extractZip(byte[] zipBytes, Path temp) throws IOException {
        int entries = 0;
        long total = 0;
        Path realTemp = temp.toRealPath();
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(zipBytes), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                String path = normalizeEntryName(entry.getName());
                if (path.isEmpty()) continue;
                if (++entries > props.getMaxPackageEntries()) {
                    throw new BusinessException(400, "技能包条目过多 (上限 " + props.getMaxPackageEntries() + ")",
                            "SKILL_PACKAGE_TOO_LARGE");
                }
                Path target = temp.resolve(path).normalize();
                if (!target.startsWith(temp)) {
                    throw new BusinessException(400, "非法的技能包路径: " + entry.getName(), "SKILL_PACKAGE_INVALID");
                }
                if (entry.isDirectory() || path.endsWith("/")) {
                    Files.createDirectories(target);
                    if (!target.toRealPath().startsWith(realTemp)) throw zipEscape(entry.getName());
                    continue;
                }
                if (target.getParent() != null) {
                    Files.createDirectories(target.getParent());
                    if (!target.getParent().toRealPath().startsWith(realTemp)) throw zipEscape(entry.getName());
                }
                if (Files.isSymbolicLink(target)) throw zipEscape(entry.getName());
                total = copyEntry(zis, target, total);
            }
        }
    }

    private static BusinessException zipEscape(String name) {
        return new BusinessException(400, "技能包路径经真实路径解析后越界: " + name, "SKILL_PACKAGE_INVALID");
    }

    /** 单条目写入：边写边计数，超单文件/总量上限立即中止并删除半成品 */
    private long copyEntry(InputStream in, Path target, long total) throws IOException {
        long size = 0;
        try (OutputStream out = Files.newOutputStream(target,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)) {
            byte[] buf = new byte[BUF_SIZE];
            int read;
            while ((read = in.read(buf)) != -1) {
                size += read;
                long nextTotal = total + read;
                if (size > props.getMaxPackageFileBytes() || nextTotal > props.getMaxPackageTotalBytes()) {
                    Files.deleteIfExists(target);
                    throw new BusinessException(400, "技能包过大 (单文件上限 " + props.getMaxPackageFileBytes()
                            + " 字节, 总量上限 " + props.getMaxPackageTotalBytes() + " 字节)",
                            "SKILL_PACKAGE_TOO_LARGE");
                }
                out.write(buf, 0, read);
            }
        }
        return total + size;
    }

    /**
     * 归一化 zip 条目路径并拒绝绝对路径/盘符/..；目录项保留尾部 / 供调用方识别。
     * 拒绝以 '.' 或空格结尾的路径段 —— Win32 会把 "dir/.. " 截断成 "dir/.." 造成路径穿越。
     */
    static String normalizeEntryName(String raw) {
        String name = raw == null ? "" : raw.trim().replace('\\', '/');
        while (name.startsWith("./")) name = name.substring(2);
        if (name.isEmpty()) return "";
        if (name.startsWith("/") || name.contains(":") || name.indexOf('\0') >= 0) {
            throw new BusinessException(400, "非法的技能包路径: " + raw, "SKILL_PACKAGE_INVALID");
        }
        String trimmedSlash = name.endsWith("/") ? name.substring(0, name.length() - 1) : name;
        for (String segment : trimmedSlash.split("/", -1)) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")
                    || segment.endsWith(".") || segment.endsWith(" ")) {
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

    // ===== 内部元数据骨架导入（技能市场引入用，不对外暴露） =====

    /** 从技能包导入(导入后技能为启用状态) */
    public SkillDtos.ImportResult importPackage(SkillDtos.ImportRequest req, String userId) {
        return importPackage(req, userId, true);
    }

    /**
     * 从元数据骨架导入, 并指定导入后的启用状态。
     * <p>
     * 市场引入时只有元数据骨架, 必须以停用状态落盘 —— 否则没有正文的技能会进入技能目录,
     * 白占上下文预算。V4.1 无 DB 事务, 靠"先创建、再按需停用"两步; 停用失败会记告警,
     * 不会静默留下"已启用但正文是占位"的技能。
     *
     * @param enabled 导入后是否启用; 手工导入恒为 true, 市场引入传 false
     */
    public SkillDtos.ImportResult importPackage(SkillDtos.ImportRequest req, String userId, boolean enabled) {
        SkillDtos.SkillPackage pkg = req != null ? req.getSkill() : null;
        if (pkg == null) {
            throw new BusinessException(400, "技能包为空: 请在 body 的 skill 字段中提供包内容", "SKILL_PACKAGE_EMPTY");
        }
        SkillFormat.rejectLegacySchema(pkg.getSchema());
        if (pkg.getInstructions() == null || pkg.getInstructions().isBlank()) {
            throw new BusinessException(400, "技能包缺少 instructions(技能指令正文)", "SKILL_PACKAGE_INVALID");
        }
        String name = pkg.getName() == null ? "" : pkg.getName().trim();
        if (name.isEmpty()) {
            throw new BusinessException(400, "技能包缺少 name(技能标识)", "SKILL_PACKAGE_INVALID");
        }

        boolean exists = skillService.list(false).items().stream().anyMatch(i -> i.name().equals(name));
        List<String> warnings = new ArrayList<>();
        if (exists && !Boolean.TRUE.equals(req.getOverwrite())) {
            throw new BusinessException(409,
                    "已存在同名技能: " + name + " (如需覆盖请传 overwrite=true, 否则请先改名或删除)",
                    "SKILL_EXISTS");
        }

        SkillDtos.SaveSkillRequest save = toSaveRequest(pkg, enabled);
        SkillDtos.SkillView view = exists
                ? skillService.update(name, save, userId, false)
                : skillService.create(save, userId);
        String action = exists ? "overwritten" : "created";

        // 血缘写 sidecar(传空值表示"不改", 覆盖导入一个没带血缘的包时不抹掉原有血缘)
        skillService.markOrigin(name, pkg.getSourceRef());

        if (view.getMissingTools() != null && !view.getMissingTools().isEmpty()) {
            warnings.add("以下依赖工具当前未注册, 相关能力暂不可用: " + String.join(", ", view.getMissingTools()));
        }
        if (!enabled) {
            skillService.setEnabled(name, false, userId, false);
            warnings.add("已以停用状态导入: 请补全内容后手工启用, 否则该技能不会进入技能目录、不会生效");
        }

        SkillDtos.ImportResult result = new SkillDtos.ImportResult();
        result.setId(view.getId());
        result.setName(view.getName());
        result.setAction(action);
        result.setWarnings(warnings);
        log.info("技能骨架导入: name={}, action={}, enabled={}, 告警 {} 条", name, action, enabled, warnings.size());
        return result;
    }

    private SkillDtos.SaveSkillRequest toSaveRequest(SkillDtos.SkillPackage p, boolean enabled) {
        SkillDtos.SaveSkillRequest save = new SkillDtos.SaveSkillRequest();
        save.setName(p.getName());
        save.setDisplayName(p.getDisplayName());
        save.setDescription(p.getDescription());
        save.setInstructions(p.getInstructions());
        save.setResources(p.getResources());
        save.setRequiredTools(p.getRequiredTools());
        save.setCategoryId(p.getCategoryId());
        save.setSourceUrl(p.getSourceUrl());
        save.setSourceRef(p.getSourceRef());
        // 市场骨架（enabled=false 或占位正文特征）落盘时显式写入 skeleton=true 标记，前端据 instructionsPending 展示「去补全」
        boolean skeleton = !enabled || (p.getInstructions() != null && p.getInstructions().contains("**正文待补全**"));
        save.setInstructionsPending(skeleton);
        return save;
    }
}
