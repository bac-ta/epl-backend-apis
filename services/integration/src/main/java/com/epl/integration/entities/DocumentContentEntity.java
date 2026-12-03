package com.epl.integration.entities;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.UUID;

/** intg.document_content — the file of a {@link DocumentEntity}, read only when the document is processed. */
@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "document_content")
public class DocumentContentEntity {

    @Id
    @Column(name = "document_id")
    private UUID documentId;

    @Column(name = "tenant_id", nullable = false, updatable = false)
    private UUID tenantId;

    @Column(nullable = false, updatable = false)
    private byte[] content;

    public DocumentContentEntity(UUID documentId, UUID tenantId, byte[] content) {
        this.documentId = documentId;
        this.tenantId = tenantId;
        this.content = content;
    }
}
