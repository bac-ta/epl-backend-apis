package com.epl.integration.entities;

import com.epl.database.AuditedEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

/** intg.document — a submitted document and its draft arrival (DocumentService). The file is {@link DocumentContentEntity}. */
@Getter
@Setter
@Entity
@Table(name = "document")
public class DocumentEntity extends AuditedEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "tenant_id", nullable = false, updatable = false)
    private UUID tenantId;

    @Column(nullable = false, updatable = false, length = 20)
    private String kind;

    @Column(name = "file_name", nullable = false, updatable = false)
    private String fileName;

    @Column(name = "content_type", nullable = false, updatable = false, length = 100)
    private String contentType;

    @Column(name = "size_bytes", nullable = false, updatable = false)
    private long sizeBytes;

    @Column(nullable = false, updatable = false)
    private byte[] sha256;

    /** RECEIVED, PROCESSING, NEEDS_REVIEW, APPROVING, APPROVED, REJECTED, FAILED */
    @Column(nullable = false, length = 12)
    private String status;

    /** epl.inbound.v1.Arrival as proto3 JSON */
    @JdbcTypeCode(SqlTypes.JSON)
    private String draft;

    /** [epl.integration.v1.DocumentIssue] as proto3 JSON */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    private String issues = "[]";

    @Column(name = "llm_calls", nullable = false)
    private int llmCalls;

    @Column(name = "processing_started_at")
    private Instant processingStartedAt;

    @Column(name = "arrival_no", length = 20)
    private String arrivalNo;

    @Column(name = "error_message", length = 1000)
    private String errorMessage;

    @Column(name = "reject_reason", length = 500)
    private String rejectReason;
}
