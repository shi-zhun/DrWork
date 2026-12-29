package com.drwork.agent.repository;

import com.drwork.agent.entity.SubagentRunEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SubagentRunRepository extends JpaRepository<SubagentRunEntity, String> {

    List<SubagentRunEntity> findByParentSessionIdOrderByCreatedAtAsc(String parentSessionId);

    void deleteByParentSessionId(String parentSessionId);
}
