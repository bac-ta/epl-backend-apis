package com.epl.integration.grpc;

import com.epl.grpc.server.models.annotations.GrpcServer;
import com.epl.integration.configurations.DocumentIntakeProperties;
import com.epl.integration.services.DocumentStore;
import com.epl.integration.services.DocumentWorkflow;
import com.epl.integration.v1.Document;
import com.epl.integration.v1.DocumentActionRequest;
import com.epl.integration.v1.DocumentChunk;
import com.epl.integration.v1.DocumentServiceGrpc;
import com.epl.integration.v1.GetDocumentRequest;
import com.epl.integration.v1.ListDocumentsRequest;
import com.epl.integration.v1.ListDocumentsResponse;
import com.epl.integration.v1.RejectDocumentRequest;
import com.epl.integration.v1.UpdateDocumentDraftRequest;
import com.epl.service.core.GrpcCalls;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import lombok.RequiredArgsConstructor;

import java.io.ByteArrayOutputStream;

/**
 * gRPC endpoint epl.integration.v1.DocumentService (contract: proto/src/main/proto/epl/integration/v1/integration.proto).
 * The gateway streams uploads to SubmitDocument from POST /api/files/documents.
 */
@RequiredArgsConstructor
@GrpcServer(DocumentServiceGrpc.class)
public class DocumentGrpcServer extends DocumentServiceGrpc.DocumentServiceImplBase {

    private final DocumentWorkflow workflow;
    private final DocumentStore store;
    private final DocumentIntakeProperties properties;

    /** Header first, then the bytes; refused as soon as the file grows past the limit. */
    @Override
    public StreamObserver<DocumentChunk> submitDocument(StreamObserver<Document> responseObserver) {
        var maxBytes = properties.maxFileSize().toBytes();
        return new StreamObserver<>() {
            private DocumentChunk.Header header;
            private final ByteArrayOutputStream content = new ByteArrayOutputStream();
            private boolean failed;

            @Override
            public void onNext(DocumentChunk chunk) {
                if (failed) {
                    return;
                }
                if (header == null) {
                    if (!chunk.hasHeader()) {
                        fail(Status.INVALID_ARGUMENT.withDescription("The first message must carry the header"));
                        return;
                    }
                    header = chunk.getHeader();
                    return;
                }
                if (chunk.hasHeader()) {
                    fail(Status.INVALID_ARGUMENT.withDescription("Only the first message carries a header"));
                    return;
                }
                if (content.size() + (long) chunk.getData().size() > maxBytes) {
                    fail(Status.INVALID_ARGUMENT.withDescription("The file is larger than " + properties.maxFileSize().toMegabytes() + " MB"));
                    return;
                }
                content.writeBytes(chunk.getData().toByteArray());
            }

            @Override
            public void onError(Throwable t) {
                failed = true;
            }

            @Override
            public void onCompleted() {
                if (failed) {
                    return;
                }
                if (header == null) {
                    fail(Status.INVALID_ARGUMENT.withDescription("No file was sent"));
                    return;
                }
                GrpcCalls.unary(responseObserver, () -> workflow.submit(header.getKind(), header.getFileName(),
                        header.getContentType(), content.toByteArray()));
            }

            private void fail(Status status) {
                failed = true;
                responseObserver.onError(status.asRuntimeException());
            }
        };
    }

    @Override
    public void getDocument(GetDocumentRequest request, StreamObserver<Document> responseObserver) {
        GrpcCalls.unary(responseObserver, () -> store.get(request.getId()));
    }

    @Override
    public void listDocuments(ListDocumentsRequest request, StreamObserver<ListDocumentsResponse> responseObserver) {
        GrpcCalls.unary(responseObserver, () -> store.list(request));
    }

    @Override
    public void updateDocumentDraft(UpdateDocumentDraftRequest request, StreamObserver<Document> responseObserver) {
        GrpcCalls.unary(responseObserver, () -> workflow.updateDraft(request.getId(), request.getDraft(), request.getVersion()));
    }

    @Override
    public void retryDocument(DocumentActionRequest request, StreamObserver<Document> responseObserver) {
        GrpcCalls.unary(responseObserver, () -> workflow.retry(request.getId(), request.getVersion()));
    }

    @Override
    public void approveDocument(DocumentActionRequest request, StreamObserver<Document> responseObserver) {
        GrpcCalls.unary(responseObserver, () -> workflow.approve(request.getId(), request.getVersion()));
    }

    @Override
    public void rejectDocument(RejectDocumentRequest request, StreamObserver<Document> responseObserver) {
        GrpcCalls.unary(responseObserver, () -> workflow.reject(request.getId(), request.getVersion(), request.getReason()));
    }
}
