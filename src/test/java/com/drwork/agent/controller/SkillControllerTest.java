package com.drwork.agent.controller;

import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.dto.SkillDtos;
import com.drwork.agent.skill.SkillPackageService;
import com.drwork.agent.skill.SkillProperties;
import com.drwork.agent.skill.SkillService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.codec.multipart.FilePart;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;

/**
 * SkillController 端点测试 (V4.1 重构): 验证端点形状与响应式包装, 业务规则在 Service 测试覆盖。
 */
class SkillControllerTest {

    private SkillService service;
    private SkillPackageService packageService;
    private SkillController controller;

    @BeforeEach
    void setUp() {
        service = Mockito.mock(SkillService.class);
        packageService = Mockito.mock(SkillPackageService.class);
        controller = new SkillController(service, packageService, new SkillProperties());
    }

    @Test
    @DisplayName("列表端点透传 forceReload 并返回 SkillList")
    void listEndpoint() {
        SkillDtos.SkillList list = new SkillDtos.SkillList(List.of(), List.of());
        Mockito.when(service.list(true)).thenReturn(list);

        StepVerifier.create(controller.list(true))
                .assertNext(r -> {
                    assertEquals(0, r.getData().items().size());
                    assertEquals(0, r.getData().errors().size());
                })
                .verifyComplete();
        Mockito.verify(service).list(true);
    }

    @Test
    @DisplayName("详情端点按 name 查询")
    void getEndpoint() {
        SkillDtos.SkillView view = new SkillDtos.SkillView();
        view.setName("contract-review");
        Mockito.when(service.get(anyString(), any(), anyBoolean())).thenReturn(view);

        StepVerifier.create(controller.get("contract-review"))
                .assertNext(r -> assertEquals("contract-review", r.getData().getName()))
                .verifyComplete();
    }

    @Test
    @DisplayName("创建端点透传请求")
    void createEndpoint() {
        SkillDtos.SaveSkillRequest req = new SkillDtos.SaveSkillRequest();
        req.setName("contract-review");
        SkillDtos.SkillView view = new SkillDtos.SkillView();
        view.setName("contract-review");
        Mockito.when(service.create(any(), any())).thenReturn(view);

        StepVerifier.create(controller.create(req))
                .assertNext(r -> assertEquals("contract-review", r.getData().getName()))
                .verifyComplete();
    }

    @Test
    @DisplayName("启用/停用端点透传 enabled")
    void setEnabledEndpoint() {
        SkillDtos.SkillView view = new SkillDtos.SkillView();
        view.setEnabled(false);
        Mockito.when(service.setEnabled(anyString(), anyBoolean(), any(), anyBoolean())).thenReturn(view);

        StepVerifier.create(controller.setEnabled("contract-review", false))
                .assertNext(r -> assertEquals(false, r.getData().isEnabled()))
                .verifyComplete();
    }

    @Test
    @DisplayName("导入端点读取 multipart zip 并透传 overwrite")
    void importEndpoint() {
        SkillDtos.ImportResult result = new SkillDtos.ImportResult();
        result.setAction("created");
        Mockito.when(packageService.importZip(any(byte[].class), eq(true), isNull())).thenReturn(result);
        FilePart file = Mockito.mock(FilePart.class);
        DataBuffer buffer = new DefaultDataBufferFactory().wrap("zip-bytes".getBytes(StandardCharsets.UTF_8));
        Mockito.when(file.content()).thenReturn(Flux.just(buffer));

        StepVerifier.create(controller.importPackage(file, true))
                .assertNext(r -> assertEquals("created", r.getData().getAction()))
                .verifyComplete();
        Mockito.verify(packageService).importZip(any(byte[].class), eq(true), isNull());
    }

    @Test
    @DisplayName("导出端点返回 zip 字节流")
    void exportEndpoint() {
        byte[] bytes = "PK-zip".getBytes(StandardCharsets.UTF_8);
        Mockito.when(packageService.exportZip("contract-review", null, false)).thenReturn(bytes);

        StepVerifier.create(controller.exportPackage("contract-review"))
                .assertNext(r -> {
                    assertEquals("application/zip", String.valueOf(r.getHeaders().getContentType()));
                    assertArrayEquals(bytes, r.getBody());
                })
                .verifyComplete();
    }

    @Test
    @DisplayName("导入端点上传字节超过上限直接 400，不进入解压逻辑")
    void importEndpointRejectsOversizedUpload() {
        SkillProperties small = new SkillProperties();
        small.setMaxPackageTotalBytes(4);
        controller = new SkillController(service, packageService, small);
        FilePart file = Mockito.mock(FilePart.class);
        DataBuffer b1 = new DefaultDataBufferFactory().wrap("123".getBytes(StandardCharsets.UTF_8));
        DataBuffer b2 = new DefaultDataBufferFactory().wrap("456".getBytes(StandardCharsets.UTF_8));
        Mockito.when(file.content()).thenReturn(Flux.just(b1, b2));

        StepVerifier.create(controller.importPackage(file, false))
                .expectErrorSatisfies(err -> {
                    BusinessException be = (BusinessException) err;
                    assertEquals(400, be.getCode());
                    assertEquals("SKILL_PACKAGE_TOO_LARGE", be.getErrorCode());
                })
                .verify();
        Mockito.verify(packageService, Mockito.never()).importZip(any(), anyBoolean(), any());
    }
}
