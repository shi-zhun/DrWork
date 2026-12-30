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
import org.springframework.http.HttpHeaders;
import org.springframework.http.codec.multipart.FilePart;
import reactor.core.publisher.Flux;
import reactor.test.StepVerifier;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;

/**
 * SkillController 的边界契约：导出响应头、上传大小上限。
 * <p>
 * 纯参数透传（列表/详情/创建/启停）由 Service 测试覆盖，不在这里重复回显 mock 返回值。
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
    @DisplayName("导出端点返回 zip 字节流与浏览器下载所需响应头")
    void exportEndpoint() {
        byte[] bytes = "PK-zip".getBytes(StandardCharsets.UTF_8);
        Mockito.when(packageService.exportZip("contract-review", null, false)).thenReturn(bytes);

        StepVerifier.create(controller.exportPackage("contract-review"))
                .assertNext(r -> {
                    assertEquals("application/zip", String.valueOf(r.getHeaders().getContentType()));
                    assertArrayEquals(bytes, r.getBody());
                    String disposition = r.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION);
                    assertTrue(disposition != null && disposition.contains("attachment")
                            && disposition.contains("contract-review.zip"), "必须带下载文件名且做 RFC 5987 编码");
                    assertEquals(String.valueOf(bytes.length),
                            r.getHeaders().getFirst(HttpHeaders.CONTENT_LENGTH), "长度必须是实际字节数");
                    assertEquals("nosniff", r.getHeaders().getFirst("X-Content-Type-Options"));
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
