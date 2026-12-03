package com.epl.integration.repositories;

import com.epl.integration.entities.DocumentEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.Collection;
import java.util.Optional;
import java.util.UUID;

public interface DocumentRepository extends JpaRepository<DocumentEntity, UUID> {

    Optional<DocumentEntity> findByTenantIdAndId(UUID tenantId, UUID id);

    /** allStatuses = true ignores statuses */
    @Query("""
            select d from DocumentEntity d
            where d.tenantId = :tenantId
              and (:allStatuses = true or d.status in :statuses)
            """)
    Page<DocumentEntity> search(UUID tenantId, boolean allStatuses, Collection<String> statuses, Pageable pageable);

    /** The file already submitted and not rejected (ux_document_file). */
    @Query("select d from DocumentEntity d where d.tenantId = :tenantId and d.sha256 = :sha256 and d.status <> 'REJECTED'")
    Optional<DocumentEntity> findLiveBySha256(UUID tenantId, byte[] sha256);
}
