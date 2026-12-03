package com.epl.integration.services;

import com.epl.inbound.v1.Arrival;
import com.epl.integration.configurations.DocumentIntakeProperties;
import com.epl.integration.documents.CallerCredentials;
import com.epl.integration.documents.DraftChecker;
import com.epl.integration.documents.IntakeBackends;
import com.epl.integration.documents.Issue;
import com.epl.integration.v1.Document;
import com.epl.service.core.CallLoggingServerInterceptor;
import com.epl.service.core.Errors;
import com.epl.service.core.RequestContext;
import com.epl.service.core.security.CallerToken;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import org.slf4j.MDC;

import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * The actions of DocumentService. Calls to other services and to the LLM happen between the short
 * transactions of {@link DocumentStore}, always with the access of the user calling the action.
 */
public class DocumentWorkflow {

    private static final Set<String> KINDS = Set.of("ARRIVAL");

    private final DocumentStore store;
    private final DocumentProcessor processor;
    private final DraftChecker checker;
    private final IntakeBackends backends;
    private final DocumentIntakeProperties properties;

    public DocumentWorkflow(DocumentStore store, DocumentProcessor processor, DraftChecker checker,
                            IntakeBackends backends, DocumentIntakeProperties properties) {
        this.store = store;
        this.processor = processor;
        this.checker = checker;
        this.backends = backends;
        this.properties = properties;
    }

    /** Stores the file and starts reading it with the caller's access. */
    public Document submit(String kind, String fileName, String contentType, byte[] content) {
        RequestContext.current().requireTenant();
        var documentKind = kind.isBlank() ? "ARRIVAL" : kind.trim().toUpperCase(Locale.ROOT);
        if (!KINDS.contains(documentKind)) {
            throw Errors.invalid("Document kind " + kind + " is not supported (ARRIVAL)");
        }
        if (content.length == 0) {
            throw Errors.invalid("The file is empty");
        }
        var name = Errors.required(fileName, "file_name");
        var type = contentType.isBlank() ? "application/octet-stream" : contentType;
        var caller = caller();
        var document = store.submit(documentKind, abbreviate(name, 255), abbreviate(type, 100), content);
        processor.enqueue(UUID.fromString(document.getId()), caller);
        return document;
    }

    public Document retry(String id, int version) {
        var caller = caller();
        var document = store.resetForRetry(id, version, properties.staleAfter());
        processor.enqueue(UUID.fromString(document.getId()), caller);
        return document;
    }

    /** Replaces the draft with the reviewer's and checks it again. */
    public Document updateDraft(String id, Arrival draft, int version) {
        var snapshot = store.snapshot(id, version);
        if (!DocumentStore.NEEDS_REVIEW.equals(snapshot.status())) {
            throw Errors.failedPrecondition("Document " + id + " is " + snapshot.status() + "; only NEEDS_REVIEW can be edited");
        }
        // the reviewer may edit ext, but the intake data (document id, declared total) stays the document's
        var ext = draft.getExt().toBuilder().removeFields(DraftChecker.EXT_INTAKE);
        snapshot.draft().map(Arrival::getExt)
                .filter(previous -> previous.containsFields(DraftChecker.EXT_INTAKE))
                .ifPresent(previous -> ext.putFields(DraftChecker.EXT_INTAKE, previous.getFieldsOrThrow(DraftChecker.EXT_INTAKE)));
        var edited = draft.toBuilder().setExt(ext).build();
        var checked = checker.check(edited, lookups(caller()));
        return store.saveReview(snapshot.id(), snapshot.version(), checked.draft(), checked.issues(), null);
    }

    /**
     * Checks the draft again as the approving user and creates the arrival. Refused while an ERROR remains; the
     * fresh issues are saved so the reviewer sees why.
     */
    public Document approve(String id, int version) {
        var snapshot = store.snapshot(id, version);
        if (!DocumentStore.NEEDS_REVIEW.equals(snapshot.status())) {
            throw Errors.failedPrecondition("Document " + id + " is " + snapshot.status() + "; only NEEDS_REVIEW can be approved");
        }
        var draft = snapshot.draft().orElseThrow(() -> Errors.failedPrecondition("Document " + id + " has no draft"));
        var caller = caller();
        var checked = checker.check(draft, lookups(caller));
        if (checked.hasErrors()) {
            store.saveReview(snapshot.id(), snapshot.version(), checked.draft(), checked.issues(), null);
            var errors = checked.issues().stream().filter(Issue::blocking).count();
            throw Errors.failedPrecondition(errors + " problem(s) must be fixed before approving: see the document's issues");
        }
        store.startApproval(snapshot.id(), snapshot.version(), checked.draft(), checked.issues());
        String arrivalNo;
        try {
            arrivalNo = backends.arrivals(caller).create(DraftChecker.forRegistration(checked.draft(), id));
        } catch (StatusRuntimeException e) {
            store.approvalFailed(snapshot.id(), describe(e.getStatus()));
            throw e;
        } catch (RuntimeException e) {
            store.approvalFailed(snapshot.id(), "unexpected error");
            throw e;
        }
        return store.approved(snapshot.id(), arrivalNo, checked.draft());
    }

    public Document reject(String id, int version, String reason) {
        return store.reject(id, version, reason);
    }

    // -------------------------------------------------------------------------

    private DraftChecker.Lookups lookups(CallerCredentials caller) {
        return new DraftChecker.Lookups(backends.products(caller), backends.arrivals(caller), store::findAlias);
    }

    /** The access of the current call, used for the other services on its behalf. */
    private static CallerCredentials caller() {
        var context = RequestContext.current();
        var token = CallerToken.current().orElseThrow(() ->
                Status.UNAUTHENTICATED.withDescription("An access token is required").asRuntimeException());
        return new CallerCredentials(token, context.companyCode(), context.warehouseCode(), context.customerCode(),
                MDC.get(CallLoggingServerInterceptor.MDC_REQUEST_ID));
    }

    private static String describe(Status status) {
        return status.getDescription() == null ? status.getCode().toString()
                : status.getCode() + ": " + status.getDescription();
    }

    private static String abbreviate(String text, int max) {
        return text.length() <= max ? text : text.substring(0, max);
    }
}
