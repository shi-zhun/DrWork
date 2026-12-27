package com.drwork.agent.repository;

import com.drwork.agent.entity.SessionWorktreeEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** Worktree 任务元数据仓储 (V4.2)。 */
@Repository
public interface SessionWorktreeRepository extends JpaRepository<SessionWorktreeEntity, String> {

    Optional<SessionWorktreeEntity> findBySessionId(String sessionId);

    List<SessionWorktreeEntity> findBySessionIdIn(Collection<String> sessionIds);

    List<SessionWorktreeEntity> findByParentWorkspaceId(String parentWorkspaceId);

    Optional<SessionWorktreeEntity> findByWorktreeWorkspaceId(String worktreeWorkspaceId);

    /** V4.2 finish: 某父空间下未处于指定状态的任务（用于候选列表/上限检查） */
    List<SessionWorktreeEntity> findByParentWorkspaceIdAndStatusNot(String parentWorkspaceId, String status);

    long countByParentWorkspaceIdAndStatusNot(String parentWorkspaceId, String status);
}
