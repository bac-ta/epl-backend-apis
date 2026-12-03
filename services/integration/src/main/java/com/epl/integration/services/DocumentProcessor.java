package com.epl.integration.services;

import com.epl.integration.documents.ArrivalExtractor;
import com.epl.integration.documents.CallerCredentials;
import com.epl.integration.documents.DocumentGraph;
import com.epl.integration.documents.DocumentReader;
import com.epl.integration.documents.DraftChecker;
import com.epl.integration.documents.IntakeBackends;
import com.epl.service.core.CallLoggingServerInterceptor;
import com.epl.service.core.RequestContext;
import io.grpc.Context;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.OptimisticLockingFailureException;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Runs {@link DocumentGraph} for submitted documents on a small pool, outside the gRPC call (reading takes
 * longer than a call may last). Each run gets the tenant context of the submission (Row-Level Security,
 * created_by) and its user's access for the other services; nothing of it is persisted.
 * <p>
 * A document whose run never ends (the service stopped) stays PROCESSING; RetryDocument takes it again after
 * {@code staleAfter}.
 */
public class DocumentProcessor {

    private static final Logger logger = LoggerFactory.getLogger(DocumentProcessor.class);

    private final DocumentStore store;
    private final DocumentGraph graph;
    private final IntakeBackends backends;
    private final ThreadPoolExecutor executor;

    public DocumentProcessor(DocumentStore store, DocumentGraph graph, IntakeBackends backends,
                             int concurrency, int queueCapacity) {
        this.store = store;
        this.graph = graph;
        this.backends = backends;
        var threads = new AtomicInteger();
        this.executor = new ThreadPoolExecutor(concurrency, concurrency, 0, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(queueCapacity), runnable -> {
            var thread = new Thread(runnable, "document-intake-" + threads.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
    }

    /** Queues the document; when the queue is full it FAILS at once ("retry later") rather than waiting. */
    public void enqueue(UUID documentId, CallerCredentials caller) {
        var context = RequestContext.current();
        try {
            // a fresh gRPC context: the submitting call ends now and must not cancel the run
            executor.execute(() -> context.attach(Context.ROOT).run(() -> process(documentId, caller)));
        } catch (RejectedExecutionException e) {
            logger.warn("Document {} not queued: {} waiting", documentId, executor.getQueue().size());
            store.failProcessing(documentId, "Too many documents are being read; retry this one in a few minutes");
        }
    }

    void process(UUID documentId, CallerCredentials caller) {
        if (caller.requestId() != null) {
            MDC.put(CallLoggingServerInterceptor.MDC_REQUEST_ID, caller.requestId());
        }
        Optional<DocumentStore.Work> work;
        try {
            work = store.startProcessing(documentId);
        } catch (OptimisticLockingFailureException e) {
            work = Optional.empty(); // another worker claimed it at the same moment: it is that worker's
        } catch (RuntimeException e) {
            logger.error("Document {} could not be claimed; it stays RECEIVED (RetryDocument)", documentId, e);
            work = Optional.empty();
        }
        if (work.isEmpty()) {
            MDC.remove(CallLoggingServerInterceptor.MDC_REQUEST_ID);
            return;
        }
        try {
            var lookups = new DraftChecker.Lookups(backends.products(caller), backends.arrivals(caller), store::findAlias);
            var state = graph.run(new DocumentGraph.Input(documentId.toString(), work.get().fileName(),
                    work.get().content(), lookups));
            store.finishProcessing(documentId, state.draft().orElseThrow(), state.issues(), state.llmCalls());
            logger.info("Document {} read: {}", documentId, String.join("; ", state.trace()));
        } catch (DocumentReader.DocumentReadException | ArrivalExtractor.ExtractionException e) {
            logger.info("Document {} failed: {}", documentId, e.getMessage());
            store.failProcessing(documentId, e.getMessage());
        } catch (StatusRuntimeException e) {
            logger.warn("Document {} failed calling another service: {}", documentId, e.getStatus());
            store.failProcessing(documentId, message(e.getStatus()));
        } catch (RuntimeException e) {
            logger.error("Document {} failed", documentId, e);
            store.failProcessing(documentId, "Unexpected error while reading the document; retry it");
        } finally {
            MDC.remove(CallLoggingServerInterceptor.MDC_REQUEST_ID);
        }
    }

    private static String message(Status status) {
        return switch (status.getCode()) {
            case UNAUTHENTICATED -> "The session ended before the document was read; sign in and retry it";
            case PERMISSION_DENIED -> "No access to check this document: " + status.getDescription();
            default -> "A service needed to check the document did not answer (" + status.getCode() + "); retry it";
        };
    }

    @PreDestroy
    public void shutdown() throws InterruptedException {
        executor.shutdown();
        if (!executor.awaitTermination(30, TimeUnit.SECONDS)) {
            executor.shutdownNow();
        }
    }
}
