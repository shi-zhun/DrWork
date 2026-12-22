package com.drwork.agent.repository;

import com.drwork.agent.entity.DocumentEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface DocumentRepository extends JpaRepository<DocumentEntity, String> {

    List<DocumentEntity> findByKbIdOrderByCreatedAtDesc(String kbId);

    List<DocumentEntity> findByUserIdOrderByCreatedAtDesc(String userId);
}
