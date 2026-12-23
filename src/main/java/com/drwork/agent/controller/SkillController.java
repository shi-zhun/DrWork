package com.drwork.agent.controller;

import com.drwork.agent.common.Result;
import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.dto.SkillDtos;
import com.drwork.agent.skill.SkillPackageService;
import com.drwork.agent.skill.SkillProperties;
import com.drwork.agent.skill.SkillService;
import com.drwork.agent.workspace.WorkspaceExportService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * 技能接口 (V4.1 重构: SKILL.md 目录包)。
 * <p>
 * 端点:
 * <ul>
 *   <li>GET    /api/skills?forceReload=    技能目录(三级扫描结果 + 错误清单)</li>
 *   <li>GET    /api/skills/{name}          技能详情(含正文与资源)</li>
 *   <li>POST   /api/skills                 创建(写到用户级目录)</li>
 *   <li>PUT    /api/skills/{name}          更新</li>
 *   <li>DELETE /api/skills/{name}          删除</li>
 *   <li>POST   /api/skills/{name}/enabled  启用/停用</li>
 *   <li>POST   /api/skills/import          整包 ZIP 导入(multipart)</li>
 *   <li>GET    /api/skills/{name}/export   整包 ZIP 导出</li>
 * </ul>
 * <p>
 * <b>归属口径变了</b>: V3.1 用 {@code OwnershipGuard} 按 DB 行判归属; V4.1 技能归属由
 * 目录层级决定(内置只读 / 工作区 / 用户级 OS 隔离), 故不再做行级归属校验。
 * 文件 IO 是阻塞调用, 统一切 boundedElastic。
 */
@Slf4j
@RestController
@RequestMapping("/api/skills")
@RequiredArgsConstructor
@Tag(name = "技能", description = "V4.1: SKILL.md 目录包 + 三级文件发现")
public class SkillController {

    private final SkillService skillService;
    private final SkillPackageService packageService;
    private final SkillProperties props;

    @Operation(summary = "技能目录", description = "三级扫描结果(技能清单 + 错误清单); forceReload=true 立即重扫")
    @ApiResponse(responseCode = "200", content = @Content(schema = @Schema(implementation = SkillDtos.SkillList.class)))
    @GetMapping
    public Mono<Result<SkillDtos.SkillList>> list(
            @Parameter(description = "true=跳过缓存立即重扫") @RequestParam(defaultValue = "false") boolean forceReload) {
        return Mono.fromCallable(() -> Result.success(skillService.list(forceReload)))
                .subscribeOn(Schedulers.boundedElastic());
    }

    @Operation(summary = "技能详情", description = "含技能正文与参考资源内容")
    @ApiResponse(responseCode = "404", description = "技能不存在")
    @GetMapping("/{name}")
    public Mono<Result<SkillDtos.SkillView>> get(@PathVariable String name) {
        return Mono.fromCallable(() -> Result.success(skillService.get(name, null, false)))
                .subscribeOn(Schedulers.boundedElastic());
    }

    @Operation(summary = "创建技能",
            description = "标识须 kebab-case; 正文与资源有大小上限, 仅支持文本(不携带可执行内容)")
    @PostMapping
    public Mono<Result<SkillDtos.SkillView>> create(@RequestBody SkillDtos.SaveSkillRequest req) {
        return Mono.fromCallable(() -> Result.success(skillService.create(req, null)))
                .subscribeOn(Schedulers.boundedElastic());
    }

    @Operation(summary = "更新技能")
    @ApiResponse(responseCode = "404", description = "技能不存在")
    @PutMapping("/{name}")
    public Mono<Result<SkillDtos.SkillView>> update(
            @PathVariable String name, @RequestBody SkillDtos.SaveSkillRequest req) {
        return Mono.fromCallable(() -> Result.success(skillService.update(name, req, null, false)))
                .subscribeOn(Schedulers.boundedElastic());
    }

    @Operation(summary = "删除技能", description = "内置技能不可删除")
    @ApiResponse(responseCode = "404", description = "技能不存在")
    @DeleteMapping("/{name}")
    public Mono<Result<Void>> delete(@PathVariable String name) {
        return Mono.fromCallable(() -> {
            skillService.delete(name, null, false);
            return Result.<Void>success(null);
        }).subscribeOn(Schedulers.boundedElastic());
    }

    @Operation(summary = "启用/停用技能", description = "停用后不再进入模型可见的技能目录")
    @PostMapping("/{name}/enabled")
    public Mono<Result<SkillDtos.SkillView>> setEnabled(
            @PathVariable String name, @RequestParam boolean enabled) {
        return Mono.fromCallable(() -> Result.success(skillService.setEnabled(name, enabled, null, false)))
                .subscribeOn(Schedulers.boundedElastic());
    }

    @Operation(summary = "导入技能包",
            description = "上传整包 .zip（根目录或唯一子目录含 SKILL.md，原样保留 references/assets/scripts）；"
                    + "同名默认拒绝, overwrite=true 才覆盖；旧 dcdr-skill/v1 JSON 包不再作为导入格式")
    @PostMapping(value = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Mono<Result<SkillDtos.ImportResult>> importPackage(
            @Parameter(description = "技能整包 .zip", required = true,
                    schema = @Schema(type = "string", format = "binary"))
            @RequestPart("file") FilePart file,
            @Parameter(description = "同名时是否覆盖") @RequestParam(defaultValue = "false") boolean overwrite) {
        long limit = props.getMaxPackageTotalBytes();
        int maxBytes = (int) Math.min(Integer.MAX_VALUE, Math.max(0L, limit));
        return DataBufferUtils.join(file.content(), maxBytes)
                .map(buffer -> {
                    try {
                        byte[] bytes = new byte[buffer.readableByteCount()];
                        buffer.read(bytes);
                        return bytes;
                    } finally {
                        DataBufferUtils.release(buffer);
                    }
                })
                .defaultIfEmpty(new byte[0])
                .onErrorMap(DataBufferLimitException.class, e -> new BusinessException(
                        400, "技能包上传大小超过上限 (" + limit + " 字节)", "SKILL_PACKAGE_TOO_LARGE"))
                .flatMap(bytes -> Mono.fromCallable(
                        () -> Result.success(packageService.importZip(bytes, overwrite, null))))
                .subscribeOn(Schedulers.boundedElastic());
    }

    @Operation(summary = "导出技能包", description = "产出整包 .zip（SKILL.md + references/assets/scripts + 附属文件）")
    @ApiResponse(responseCode = "404", description = "技能不存在")
    @GetMapping("/{name}/export")
    public Mono<ResponseEntity<byte[]>> exportPackage(@PathVariable String name) {
        return Mono.fromCallable(() -> packageService.exportZip(name, null, false))
                .subscribeOn(Schedulers.boundedElastic())
                .map(bytes -> ResponseEntity.ok()
                        .header(HttpHeaders.CONTENT_DISPOSITION, WorkspaceExportService.contentDisposition(name + ".zip"))
                        .header(HttpHeaders.CONTENT_LENGTH, String.valueOf(bytes.length))
                        .contentType(MediaType.parseMediaType("application/zip"))
                        .header("X-Content-Type-Options", "nosniff")
                        .body(bytes));
    }
}
