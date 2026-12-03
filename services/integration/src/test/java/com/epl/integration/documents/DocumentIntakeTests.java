package com.epl.integration.documents;

import com.epl.inbound.v1.Arrival;
import com.epl.integration.v1.Document;
import com.epl.integration.v1.DocumentActionRequest;
import com.epl.integration.v1.DocumentChunk;
import com.epl.integration.v1.DocumentServiceGrpc;
import com.epl.integration.v1.GetDocumentRequest;
import com.epl.integration.v1.ListDocumentsRequest;
import com.epl.integration.v1.RejectDocumentRequest;
import com.epl.integration.v1.UpdateDocumentDraftRequest;
import com.epl.service.core.test.EplServiceTestConfiguration;
import com.epl.service.core.test.EplTestDatabase;
import com.epl.service.core.test.GrpcTestServer;
import com.google.protobuf.ByteString;
import io.grpc.Channel;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/**
 * Document intake end to end over gRPC, with the database: submit, background reading, review, approval
 * (the arrival is created as the approving user), learnt product codes, duplicates and tenant isolation.
 * The LLM and the other services are stand-ins: {@link EchoExtractor} reads "row n: CODE | QTY" lines.
 */
@SpringBootTest(properties = "epl.integration.documents.default-transaction-kind=010")
@Testcontainers(disabledWithoutDocker = true)
@Import({EplServiceTestConfiguration.class, DocumentIntakeTests.StandIns.class})
class DocumentIntakeTests {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        EplTestDatabase.register(registry, "intg");
    }

    @Autowired
    private GrpcTestServer grpc;

    @Autowired
    private StandIns standIns;

    @Test
    void submitReviewApproveAndLearn() {
        var documents = DocumentServiceGrpc.newBlockingStub(grpc.tenantChannel());

        var submitted = submit(grpc.tenantChannel(), "list-1.csv", "Item,Qty\nP001,100\nZZ-9,5\n");
        assertThat(submitted.getStatus()).isEqualTo("RECEIVED");
        assertThat(submitted.getAudit().getCreatedBy()).isEqualTo("tester");

        var read = awaitStatus(documents, submitted.getId(), "NEEDS_REVIEW");
        assertThat(read.getLlmCalls()).isEqualTo(1);
        assertThat(read.getDraft().getLinesList()).extracting("productCode").containsExactly("P001", "");
        assertThat(read.getIssuesList()).extracting("code").containsExactly("PRODUCT_UNKNOWN");

        // an ERROR blocks approval; the issues stay on the document
        assertThatThrownBy(() -> documents.approveDocument(action(read)))
                .satisfies(e -> assertThat(code(e)).isEqualTo(Status.Code.FAILED_PRECONDITION));
        var current = documents.getDocument(GetDocumentRequest.newBuilder().setId(read.getId()).build());
        assertThat(current.getStatus()).isEqualTo("NEEDS_REVIEW");

        // the reviewer chooses the product
        var draft = current.getDraft().toBuilder()
                .setLines(1, current.getDraft().getLines(1).toBuilder().setProductCode("P002"))
                .build();
        var reviewed = documents.updateDocumentDraft(UpdateDocumentDraftRequest.newBuilder()
                .setId(current.getId()).setDraft(draft).setVersion(current.getAudit().getVersion()).build());
        assertThat(reviewed.getIssuesList()).isEmpty();
        assertThat(reviewed.getDraft().getLines(1).getProductName()).isEqualTo("Nut M6");

        var approved = documents.approveDocument(action(reviewed));
        assertThat(approved.getStatus()).isEqualTo("APPROVED");
        assertThat(approved.getArrivalNo()).isEqualTo("AR00000001");
        var arrival = standIns.created.getFirst();
        assertThat(arrival.getTransactionKind()).isEqualTo("010");
        assertThat(arrival.getLinesList()).extracting("productCode").containsExactly("P001", "P002");
        assertThat(arrival.getExt().getFieldsOrThrow(DraftChecker.EXT_INTAKE).getStructValue()
                .getFieldsOrThrow("documentId").getStringValue()).isEqualTo(approved.getId());
        assertThat(standIns.tokensSeen).as("other services are called with the caller's token").doesNotContainNull();

        // ZZ-9 -> P002 was learnt: the next document needs no review of that line
        var next = submit(grpc.tenantChannel(), "list-2.csv", "Item,Qty\nZZ-9,7\n");
        var nextRead = awaitStatus(documents, next.getId(), "NEEDS_REVIEW");
        assertThat(nextRead.getIssuesList()).isEmpty();
        assertThat(nextRead.getDraft().getLines(0).getProductCode()).isEqualTo("P002");
    }

    @Test
    void sameFileTwiceRejectAndOtherTenants() {
        var documents = DocumentServiceGrpc.newBlockingStub(grpc.tenantChannel());
        var content = "Item,Qty\nP001,3\n";
        var first = submit(grpc.tenantChannel(), "twice.csv", content);
        assertThatThrownBy(() -> submit(grpc.tenantChannel(), "twice-again.csv", content))
                .satisfies(e -> assertThat(code(e)).isEqualTo(Status.Code.ALREADY_EXISTS));

        var other = DocumentServiceGrpc.newBlockingStub(grpc.channel(EplTestDatabase.COMPANY, EplTestDatabase.WAREHOUSE,
                EplTestDatabase.OTHER_CUSTOMER));
        assertThatThrownBy(() -> other.getDocument(GetDocumentRequest.newBuilder().setId(first.getId()).build()))
                .satisfies(e -> assertThat(code(e)).isEqualTo(Status.Code.NOT_FOUND));
        assertThat(other.listDocuments(ListDocumentsRequest.getDefaultInstance()).getDocumentsList()).isEmpty();

        var read = awaitStatus(documents, first.getId(), "NEEDS_REVIEW");
        var rejected = documents.rejectDocument(RejectDocumentRequest.newBuilder()
                .setId(read.getId()).setVersion(read.getAudit().getVersion()).setReason("Wrong customer").build());
        assertThat(rejected.getStatus()).isEqualTo("REJECTED");
        // once rejected, the same file may be submitted again
        assertThat(submit(grpc.tenantChannel(), "twice.csv", content).getStatus()).isEqualTo("RECEIVED");
    }

    @Test
    void unreadableFileFailsAndCanBeRetried() {
        var documents = DocumentServiceGrpc.newBlockingStub(grpc.tenantChannel());
        var submitted = submit(grpc.tenantChannel(), "old.xls", new String(new byte[]{(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0},
                StandardCharsets.ISO_8859_1));
        var failed = awaitStatus(documents, submitted.getId(), "FAILED");
        assertThat(failed.getErrorMessage()).contains(".xls");

        var retried = documents.retryDocument(action(failed));
        assertThat(retried.getStatus()).isIn("RECEIVED", "PROCESSING", "FAILED");
        awaitStatus(documents, submitted.getId(), "FAILED");
    }

    // -------------------------------------------------------------------------

    private Document submit(Channel channel, String fileName, String content) {
        var result = new CompletableFuture<Document>();
        var requests = DocumentServiceGrpc.newStub(channel).submitDocument(new StreamObserver<>() {
            @Override
            public void onNext(Document value) {
                result.complete(value);
            }

            @Override
            public void onError(Throwable t) {
                result.completeExceptionally(t);
            }

            @Override
            public void onCompleted() {
            }
        });
        requests.onNext(DocumentChunk.newBuilder().setHeader(DocumentChunk.Header.newBuilder()
                .setFileName(fileName).setContentType("text/csv")).build());
        requests.onNext(DocumentChunk.newBuilder()
                .setData(ByteString.copyFrom(content, StandardCharsets.ISO_8859_1)).build());
        requests.onCompleted();
        try {
            return result.get(10, TimeUnit.SECONDS);
        } catch (java.util.concurrent.ExecutionException e) {
            throw (RuntimeException) e.getCause();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static Document awaitStatus(DocumentServiceGrpc.DocumentServiceBlockingStub documents, String id, String status) {
        var request = GetDocumentRequest.newBuilder().setId(id).build();
        await().atMost(Duration.ofSeconds(15)).until(() -> documents.getDocument(request).getStatus().equals(status));
        return documents.getDocument(request);
    }

    private static DocumentActionRequest action(Document document) {
        return DocumentActionRequest.newBuilder().setId(document.getId()).setVersion(document.getAudit().getVersion()).build();
    }

    private static Status.Code code(Throwable e) {
        return ((StatusRuntimeException) e).getStatus().getCode();
    }

    /** The LLM and masterdata / inbound, in memory. */
    @TestConfiguration(proxyBeanMethods = false)
    static class StandIns {

        final List<Arrival> created = new CopyOnWriteArrayList<>();
        final List<String> tokensSeen = new CopyOnWriteArrayList<>();

        @Bean
        @Primary
        ArrivalExtractor echoExtractor() {
            return new EchoExtractor();
        }

        @Bean
        @Primary
        IntakeBackends standInBackends() {
            return new IntakeBackends() {
                @Override
                public Products products(CallerCredentials caller) {
                    tokensSeen.add(caller.accessToken());
                    return new Products() {
                        @Override
                        public Optional<ProductRef> byCode(String code) {
                            return switch (code) {
                                case "P001" -> Optional.of(new ProductRef("P001", "Bolt M6"));
                                case "P002" -> Optional.of(new ProductRef("P002", "Nut M6"));
                                default -> Optional.empty();
                            };
                        }

                        @Override
                        public Optional<ProductRef> byBarcode(String barcode) {
                            return Optional.empty();
                        }
                    };
                }

                @Override
                public Arrivals arrivals(CallerCredentials caller) {
                    return new Arrivals() {
                        @Override
                        public List<String> withInvoice(String invoiceNo) {
                            return List.of();
                        }

                        @Override
                        public String create(Arrival arrival) {
                            created.add(arrival);
                            return "AR%08d".formatted(created.size());
                        }
                    };
                }
            };
        }
    }

    /** "row n: CODE | QTY" -> one line per row after the header; the code is the supplier's. */
    static final class EchoExtractor implements ArrivalExtractor {

        @Override
        public ExtractedArrival extract(String documentText) {
            var lines = new ArrayList<ExtractedArrival.Line>();
            for (var row : documentText.split("\n")) {
                var cells = row.substring(row.indexOf(':') + 1).split("\\|");
                if (row.startsWith("row 1:") || cells.length < 2) {
                    continue;
                }
                lines.add(new ExtractedArrival.Line(cells[0].strip(), "", "", cells[1].strip(), "", ""));
            }
            return new ExtractedArrival("2026-12-10", "", "", "", "SUP1", "", "", "", "", lines);
        }

        @Override
        public ExtractedArrival correct(String documentText, ExtractedArrival previous, List<Issue> problems) {
            return previous;
        }

        @Override
        public String name() {
            return "echo";
        }
    }
}
