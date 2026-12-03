package com.epl.integration.documents;

import java.io.Serializable;

/**
 * One problem of a draft (epl.integration.v1.DocumentIssue).
 *
 * @param lineNo 0 = header
 */
public record Issue(Severity severity, DocumentIssueCode code, String field, int lineNo, String message)
        implements Serializable {

    public enum Severity {
        /** Blocks approval. */
        ERROR,
        /** For the reviewer to look at. */
        WARNING
    }

    public static Issue error(DocumentIssueCode code, String field, int lineNo, String message) {
        return new Issue(Severity.ERROR, code, field, lineNo, message);
    }

    public static Issue warning(DocumentIssueCode code, String field, int lineNo, String message) {
        return new Issue(Severity.WARNING, code, field, lineNo, message);
    }

    public boolean blocking() {
        return severity == Severity.ERROR;
    }

    /** A blocking problem a new reading may fix. */
    public boolean repairable() {
        return blocking() && code.repairable();
    }
}
