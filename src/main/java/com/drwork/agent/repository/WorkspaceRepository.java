package com.drwork.agent.repository;

import com.drwork.agent.entity.WorkspaceEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * 工作区仓储(V3.3 F-49)。
 */
@Repository
public interface WorkspaceRepository extends JpaRepository<WorkspaceEntity, String> {

    List<WorkspaceEntity> findByUserIdOrderByUpdatedAtDesc(String userId);

    List<WorkspaceEntity> findAllByOrderByUpdatedAtDesc();

    /** V4.2: 对外列表排除 Worktree 内部空间（parentWorkspaceId 非空） */
    List<WorkspaceEntity> findByUserIdAndParentWorkspaceIdIsNullOrderByUpdatedAtDesc(String userId);

    List<WorkspaceEntity> findByParentWorkspaceIdIsNullOrderByUpdatedAtDesc();

    /** V4.2: Worktree 内部空间（父空间更新时同步档位/命令开关） */
    List<WorkspaceEntity> findByParentWorkspaceId(String parentWorkspaceId);

    /** 同一用户重复添加同一目录时提示"已存在", 而不是静默建出两条 */
    Optional<WorkspaceEntity> findFirstByUserIdAndRootPath(String userId, String rootPath);

    List<WorkspaceEntity> findByUserId(String userId);
}
