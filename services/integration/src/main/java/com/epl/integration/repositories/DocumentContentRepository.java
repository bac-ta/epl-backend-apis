package com.epl.integration.repositories;

import com.epl.integration.entities.DocumentContentEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface DocumentContentRepository extends JpaRepository<DocumentContentEntity, UUID> {
}
