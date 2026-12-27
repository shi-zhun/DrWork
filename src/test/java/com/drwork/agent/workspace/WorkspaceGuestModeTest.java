package com.drwork.agent.workspace;

import com.drwork.agent.common.exception.BusinessException;
import com.drwork.agent.dto.WorkspaceDTO;
import com.drwork.agent.entity.WorkspaceEntity;
import com.drwork.agent.repository.WorkspaceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 对外展示实例的游客限制: 账号可以发出去, 但工作区能力被锁在 READ 档 + 专用根目录下。
 * <p>
 * 这里守的是两个真实攻击路径: 游客自己传 FULL 提权, 以及把 /proc 建成只读工作区读环境变量密钥。
 */
class WorkspaceGuestModeTest {

    @TempDir
    Path tempDir;

    private WorkspaceRepository repository;
    private WorkspaceProperties properties;
    private WorkspaceService service;
    private Path allowedRoot;

    @BeforeEach
    void setUp() throws IOException {
        repository = mock(WorkspaceRepository.class);
        properties = new WorkspaceProperties();
        properties.setEnabled(true);
        allowedRoot = Files.createDirectories(tempDir.resolve("workspace"));
        properties.getGuestMode().setEnabled(true);
        properties.getGuestMode().setAllowedRoot(allowedRoot.toString());
        when(repository.findFirstByUserIdAndRootPath(anyString(), anyString())).thenReturn(Optional.empty());
        when(repository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        service = new WorkspaceService(repository, properties, new GitConfig());
    }

    @Test
    @DisplayName("游客传 FULL 档: 403, 不落库")
    void rejectsFullAccessForGuest() throws IOException {
        Path sub = Files.createDirectories(allowedRoot.resolve("sub"));
        BusinessException e = assertThrows(BusinessException.class,
                () -> service.create("guest", false, "demo", sub.toString(), "FULL"));
        assertEquals(403, e.getCode());
    }

    @Test
    @DisplayName("游客传 WRITE 档: 403")
    void rejectsWriteAccessForGuest() throws IOException {
        Path sub = Files.createDirectories(allowedRoot.resolve("sub"));
        BusinessException e = assertThrows(BusinessException.class,
                () -> service.create("guest", false, "demo", sub.toString(), "WRITE"));
        assertEquals(403, e.getCode());
    }

    @Test
    @DisplayName("游客把白名单外的目录(模拟 /proc)建成只读工作区: 403")
    void rejectsRootOutsideAllowedPath() throws IOException {
        Path outside = Files.createDirectories(tempDir.resolve("outside"));
        BusinessException e = assertThrows(BusinessException.class,
                () -> service.create("guest", false, "demo", outside.toString(), "READ"));
        assertEquals(403, e.getCode());
    }

    @Test
    @DisplayName("游客在白名单内建 READ 工作区: 允许")
    void allowsReadOnlyInsideAllowedRoot() throws IOException {
        Path sub = Files.createDirectories(allowedRoot.resolve("project"));
        WorkspaceDTO dto = service.create("guest", false, "demo", sub.toString(), "READ");
        assertEquals(WorkspaceAccess.READ, dto.getAccessLevel());
    }

    @Test
    @DisplayName("管理员不受限: guest-mode 下仍可建 FULL 工作区")
    void adminBypassesGuestLimit() throws IOException {
        Path outside = Files.createDirectories(tempDir.resolve("outside"));
        WorkspaceDTO dto = service.create("admin", true, "demo", outside.toString(), "FULL");
        assertEquals(WorkspaceAccess.FULL, dto.getAccessLevel());
    }

    @Test
    @DisplayName("游客提档到 WRITE: 403, 且实体档位不变")
    void rejectsGuestUpgrade() {
        WorkspaceEntity entity = new WorkspaceEntity();
        entity.setId("ws_1");
        entity.setAccessLevel(WorkspaceAccess.READ);
        when(repository.findById("ws_1")).thenReturn(Optional.of(entity));

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.update("ws_1", false, null, "WRITE", null));
        assertEquals(403, e.getCode());
        assertEquals(WorkspaceAccess.READ, entity.getAccessLevel());
    }

    @Test
    @DisplayName("游客开命令执行: 403")
    void rejectsGuestExec() {
        WorkspaceEntity entity = new WorkspaceEntity();
        entity.setId("ws_1");
        entity.setAccessLevel(WorkspaceAccess.WRITE);
        when(repository.findById("ws_1")).thenReturn(Optional.of(entity));

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.update("ws_1", false, null, null, true));
        assertEquals(403, e.getCode());
    }

    @Test
    @DisplayName("guest-mode 关闭时行为回到上一版: 游客可建 FULL 工作区")
    void disabledModeKeepsLegacyBehavior() throws IOException {
        properties.getGuestMode().setEnabled(false);
        Path outside = Files.createDirectories(tempDir.resolve("outside"));
        WorkspaceDTO dto = service.create("guest", false, "demo", outside.toString(), "FULL");
        assertEquals(WorkspaceAccess.FULL, dto.getAccessLevel());
    }
}
