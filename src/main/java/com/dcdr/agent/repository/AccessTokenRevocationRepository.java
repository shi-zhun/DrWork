package com.dcdr.agent.repository;

import com.dcdr.agent.entity.AccessTokenRevocationEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface AccessTokenRevocationRepository extends JpaRepository<AccessTokenRevocationEntity, String> {
}
