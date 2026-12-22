package com.drwork.agent.repository;

import com.drwork.agent.entity.AccessTokenRevocationEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface AccessTokenRevocationRepository extends JpaRepository<AccessTokenRevocationEntity, String> {
}
