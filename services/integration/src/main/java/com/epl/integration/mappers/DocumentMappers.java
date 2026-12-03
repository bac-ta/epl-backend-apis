package com.epl.integration.mappers;

import com.epl.inbound.v1.Arrival;
import com.epl.integration.documents.Issue;
import com.epl.integration.entities.DocumentEntity;
import com.epl.integration.v1.Document;
import com.epl.integration.v1.DocumentIssue;
import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.ListValue;
import com.google.protobuf.Value;
import com.google.protobuf.util.JsonFormat;

import java.util.List;

import static com.epl.service.core.Protos.audit;
import static com.epl.service.core.Protos.emptyIfNull;
import static com.epl.service.core.Protos.text;

/** intg.document <-> epl.integration.v1.Document; draft and issues are stored as proto3 JSON. */
public final class DocumentMappers {

    private static final JsonFormat.Printer PRINTER = JsonFormat.printer().omittingInsignificantWhitespace();
    private static final JsonFormat.Parser PARSER = JsonFormat.parser().ignoringUnknownFields();

    private DocumentMappers() {
    }

    /** With the draft and its issues (GetDocument and the actions). */
    public static Document document(DocumentEntity entity) {
        var builder = summary(entity).toBuilder().addAllIssues(issues(entity.getIssues()));
        draft(entity.getDraft()).ifPresent(builder::setDraft);
        return builder.build();
    }

    /** Without the draft and issues (ListDocuments). */
    public static Document summary(DocumentEntity entity) {
        return Document.newBuilder()
                .setId(text(entity.getId()))
                .setKind(entity.getKind())
                .setFileName(entity.getFileName())
                .setContentType(entity.getContentType())
                .setSizeBytes(entity.getSizeBytes())
                .setStatus(entity.getStatus())
                .setLlmCalls(entity.getLlmCalls())
                .setArrivalNo(emptyIfNull(entity.getArrivalNo()))
                .setErrorMessage(emptyIfNull(entity.getErrorMessage()))
                .setRejectReason(emptyIfNull(entity.getRejectReason()))
                .setAudit(audit(entity))
                .build();
    }

    public static java.util.Optional<Arrival> draft(String json) {
        if (json == null || json.isBlank()) {
            return java.util.Optional.empty();
        }
        try {
            var builder = Arrival.newBuilder();
            PARSER.merge(json, builder);
            return java.util.Optional.of(builder.build());
        } catch (InvalidProtocolBufferException e) {
            throw new IllegalStateException("Invalid draft in intg.document", e);
        }
    }

    public static String json(Arrival draft) {
        try {
            return PRINTER.print(draft);
        } catch (InvalidProtocolBufferException e) {
            throw new IllegalStateException(e);
        }
    }

    public static DocumentIssue issue(Issue issue) {
        return DocumentIssue.newBuilder()
                .setSeverity(issue.severity().name())
                .setCode(issue.code().name())
                .setField(issue.field())
                .setLineNo(issue.lineNo())
                .setMessage(issue.message())
                .build();
    }

    public static String json(List<Issue> issues) {
        var list = ListValue.newBuilder();
        for (var issue : issues) {
            try {
                var value = Value.newBuilder();
                PARSER.merge(PRINTER.print(issue(issue)), value);
                list.addValues(value);
            } catch (InvalidProtocolBufferException e) {
                throw new IllegalStateException(e);
            }
        }
        try {
            return PRINTER.print(list);
        } catch (InvalidProtocolBufferException e) {
            throw new IllegalStateException(e);
        }
    }

    public static List<DocumentIssue> issues(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            var list = ListValue.newBuilder();
            PARSER.merge(json, list);
            var issues = new java.util.ArrayList<DocumentIssue>();
            for (var value : list.getValuesList()) {
                var issue = DocumentIssue.newBuilder();
                PARSER.merge(PRINTER.print(value), issue);
                issues.add(issue.build());
            }
            return issues;
        } catch (InvalidProtocolBufferException e) {
            throw new IllegalStateException("Invalid issues in intg.document", e);
        }
    }
}
