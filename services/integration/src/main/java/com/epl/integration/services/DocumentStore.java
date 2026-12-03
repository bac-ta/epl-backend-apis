package com.epl.integration.services;

import com.epl.inbound.v1.Arrival;
import com.epl.integration.documents.Issue;
import com.epl.integration.entities.DocumentContentEntity;
import com.epl.integration.entities.DocumentEntity;
import com.epl.integration.mappers.DocumentMappers;
import com.epl.integration.repositories.DocumentContentRepository;
import com.epl.integration.repositories.DocumentRepository;
import com.epl.integration.repositories.ProductAliasRepository;
import com.epl.integration.v1.Document;
import com.epl.integration.v1.ListDocumentsRequest;
import com.epl.integration.v1.ListDocumentsResponse;
import com.epl.service.core.Errors;
import com.epl.service.core.Pages;
import com.epl.service.core.RequestContext;
import io.grpc.Status;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.epl.service.core.Protos.uuid;

/**
 * Every read and status change of intg.document, each in its own short transaction (LLM and gRPC calls happen
 * between them, never inside). A change names the status it expects; the optimistic lock (version) settles
 * two changes racing for the same document.
 */
@RequiredArgsConstructor
@Service
public class DocumentStore {

    static final String RECEIVED = "RECEIVED";
    static final String PROCESSING = "PROCESSING";
    static final String NEEDS_REVIEW = "NEEDS_REVIEW";
    static final String APPROVING = "APPROVING";
    static final String APPROVED = "APPROVED";
    static final String REJECTED = "REJECTED";
    static final String FAILED = "FAILED";
    private static final int MAX_MESSAGE = 1000;

    private final DocumentRepository documents;
    private final DocumentContentRepository contents;
    private final ProductAliasRepository aliases;

    /** A document ready to be read: claimed by one worker (PROCESSING). */
    public record Work(UUID id, String fileName, byte[] content) {
    }

    /** What an action needs to know of a document before calling other services. */
    public record Snapshot(UUID id, String status, int version, Optional<Arrival> draft) {
    }

    @Transactional
    public Document submit(String kind, String fileName, String contentType, byte[] content) {
        var tenantId = RequestContext.current().requireTenant();
        var sha256 = sha256(content);
        documents.findLiveBySha256(tenantId, sha256).ifPresent(existing -> {
            throw Status.ALREADY_EXISTS.withDescription("This file was already submitted as document " + existing.getId()
                    + " (" + existing.getStatus() + "); retry or reject that one").asRuntimeException();
        });
        var entity = new DocumentEntity();
        entity.setTenantId(tenantId);
        entity.setKind(kind);
        entity.setFileName(fileName);
        entity.setContentType(contentType);
        entity.setSizeBytes(content.length);
        entity.setSha256(sha256);
        entity.setStatus(RECEIVED);
        entity = documents.saveAndFlush(entity);
        contents.save(new DocumentContentEntity(entity.getId(), tenantId, content));
        return DocumentMappers.document(entity);
    }

    @Transactional(readOnly = true)
    public Document get(String id) {
        return DocumentMappers.document(find(uuid(id, "id")));
    }

    @Transactional(readOnly = true)
    public ListDocumentsResponse list(ListDocumentsRequest request) {
        var tenantId = RequestContext.current().requireTenant();
        var statuses = request.getStatusesList();
        var page = documents.search(tenantId, statuses.isEmpty(), statuses.isEmpty() ? Set.of("") : statuses,
                Pages.pageable(request.getPage(), Sort.by(Sort.Direction.DESC, "createdAt")));
        return ListDocumentsResponse.newBuilder()
                .addAllDocuments(page.map(DocumentMappers::summary).getContent())
                .setPage(Pages.response(page))
                .build();
    }

    @Transactional(readOnly = true)
    public Snapshot snapshot(String id, int version) {
        var entity = find(uuid(id, "id"));
        Errors.checkVersion(entity.getVersion(), version);
        return new Snapshot(entity.getId(), entity.getStatus(), entity.getVersion(), DocumentMappers.draft(entity.getDraft()));
    }

    // processing ---------------------------------------------------------------

    /** RECEIVED -> PROCESSING; empty when another worker has it or it is no longer waiting. */
    @Transactional
    public Optional<Work> startProcessing(UUID id) {
        var entity = find(id);
        if (!RECEIVED.equals(entity.getStatus())) {
            return Optional.empty();
        }
        entity.setStatus(PROCESSING);
        entity.setProcessingStartedAt(Instant.now());
        entity.setErrorMessage(null);
        documents.saveAndFlush(entity);
        var content = contents.findById(id).orElseThrow(() -> new IllegalStateException("Document " + id + " has no content"));
        return Optional.of(new Work(id, entity.getFileName(), content.getContent()));
    }

    /** PROCESSING -> NEEDS_REVIEW with the draft. */
    @Transactional
    public void finishProcessing(UUID id, Arrival draft, List<Issue> issues, int llmCalls) {
        var entity = find(id);
        if (!PROCESSING.equals(entity.getStatus())) {
            return; // retried or rejected meanwhile: this result is stale
        }
        entity.setStatus(NEEDS_REVIEW);
        entity.setDraft(DocumentMappers.json(draft));
        entity.setIssues(DocumentMappers.json(issues));
        entity.setLlmCalls(llmCalls);
        entity.setErrorMessage(null);
    }

    /** PROCESSING (or a submission that could not be queued, RECEIVED) -> FAILED. */
    @Transactional
    public void failProcessing(UUID id, String message) {
        var entity = find(id);
        if (!PROCESSING.equals(entity.getStatus()) && !RECEIVED.equals(entity.getStatus())) {
            return;
        }
        entity.setStatus(FAILED);
        entity.setErrorMessage(abbreviate(message));
    }

    /** Back to RECEIVED, to be read again from the start. */
    @Transactional
    public Document resetForRetry(String id, int version, Duration staleAfter) {
        var entity = find(uuid(id, "id"));
        Errors.checkVersion(entity.getVersion(), version);
        var stuck = PROCESSING.equals(entity.getStatus()) && entity.getProcessingStartedAt() != null
                && entity.getProcessingStartedAt().isBefore(Instant.now().minus(staleAfter));
        if (!Set.of(FAILED, NEEDS_REVIEW, RECEIVED).contains(entity.getStatus()) && !stuck) {
            throw Errors.failedPrecondition("Document " + id + " is " + entity.getStatus() + " and cannot be read again"
                    + (PROCESSING.equals(entity.getStatus()) ? " yet" : ""));
        }
        entity.setStatus(RECEIVED);
        entity.setDraft(null);
        entity.setIssues("[]");
        entity.setLlmCalls(0);
        entity.setErrorMessage(null);
        entity.setProcessingStartedAt(null);
        return DocumentMappers.document(documents.saveAndFlush(entity));
    }

    // review -------------------------------------------------------------------

    /** The reviewer's draft (or a draft checked again at approval) with its issues; stays NEEDS_REVIEW. */
    @Transactional
    public Document saveReview(UUID id, int version, Arrival draft, List<Issue> issues, String errorMessage) {
        var entity = find(id);
        Errors.checkVersion(entity.getVersion(), version);
        requireStatus(entity, NEEDS_REVIEW);
        entity.setDraft(DocumentMappers.json(draft));
        entity.setIssues(DocumentMappers.json(issues));
        entity.setErrorMessage(errorMessage == null ? null : abbreviate(errorMessage));
        return DocumentMappers.document(documents.saveAndFlush(entity));
    }

    /** NEEDS_REVIEW -> APPROVING: from here only this approval may go on. */
    @Transactional
    public int startApproval(UUID id, int version, Arrival draft, List<Issue> issues) {
        var entity = find(id);
        Errors.checkVersion(entity.getVersion(), version);
        requireStatus(entity, NEEDS_REVIEW);
        entity.setStatus(APPROVING);
        entity.setDraft(DocumentMappers.json(draft));
        entity.setIssues(DocumentMappers.json(issues));
        entity.setErrorMessage(null);
        return documents.saveAndFlush(entity).getVersion();
    }

    /** APPROVING -> NEEDS_REVIEW: inbound refused the arrival or could not be reached. */
    @Transactional
    public void approvalFailed(UUID id, String message) {
        var entity = find(id);
        if (APPROVING.equals(entity.getStatus())) {
            entity.setStatus(NEEDS_REVIEW);
            entity.setErrorMessage(abbreviate("The arrival was not created: " + message));
        }
    }

    /** APPROVING -> APPROVED; the product codes the reviewer confirmed are remembered for the next documents. */
    @Transactional
    public Document approved(UUID id, String arrivalNo, Arrival draft) {
        var entity = find(id);
        requireStatus(entity, APPROVING);
        entity.setStatus(APPROVED);
        entity.setArrivalNo(arrivalNo);
        var by = Optional.ofNullable(RequestContext.current().user()).orElse("system");
        var supplier = draft.getSupplier().getCode();
        for (var line : draft.getLinesList()) {
            var supplierCode = line.getSupplierProductCode();
            if (!supplierCode.isBlank() && !line.getProductCode().isBlank() && !supplierCode.equals(line.getProductCode())) {
                aliases.confirm(entity.getTenantId(), supplier, supplierCode, line.getProductCode(), by);
            }
        }
        return DocumentMappers.document(documents.saveAndFlush(entity));
    }

    @Transactional
    public Document reject(String id, int version, String reason) {
        var entity = find(uuid(id, "id"));
        Errors.checkVersion(entity.getVersion(), version);
        if (!Set.of(NEEDS_REVIEW, FAILED).contains(entity.getStatus())) {
            throw Errors.failedPrecondition("Document " + id + " is " + entity.getStatus() + "; only NEEDS_REVIEW or FAILED can be rejected");
        }
        entity.setStatus(REJECTED);
        entity.setRejectReason(Errors.required(reason, "reason"));
        return DocumentMappers.document(documents.saveAndFlush(entity));
    }

    @Transactional(readOnly = true)
    public Optional<String> findAlias(String supplierCode, String supplierProductCode) {
        return aliases.find(RequestContext.current().requireTenant(), supplierCode, supplierProductCode);
    }

    // -------------------------------------------------------------------------

    private DocumentEntity find(UUID id) {
        var tenantId = RequestContext.current().requireTenant();
        return documents.findByTenantIdAndId(tenantId, id).orElseThrow(() -> Errors.notFound("Document", id));
    }

    private static void requireStatus(DocumentEntity entity, String status) {
        if (!status.equals(entity.getStatus())) {
            throw Errors.failedPrecondition("Document " + entity.getId() + " is " + entity.getStatus() + ", not " + status);
        }
    }

    private static String abbreviate(String message) {
        return message.length() <= MAX_MESSAGE ? message : message.substring(0, MAX_MESSAGE - 1) + "…";
    }

    private static byte[] sha256(byte[] content) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(content);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
