package com.epl.integration.documents;

/**
 * Problems {@link DraftChecker} finds in a draft. {@link #repairable} ones may come from a misreading, so the
 * pipeline asks the LLM to read the document again; the others need the reviewer (or the masters).
 */
public enum DocumentIssueCode {
    NO_LINES(true),
    SCHEDULED_DATE_MISSING(false),
    SCHEDULED_DATE_INVALID(true),
    QUANTITY_INVALID(true),
    TOTAL_MISMATCH(true),
    EXPIRY_DATE_INVALID(true),
    TRANSACTION_KIND_MISSING(false),
    FIELD_TOO_LONG(false),
    PRODUCT_MISSING(false),
    PRODUCT_UNKNOWN(false),
    PRODUCT_REPEATED(false),
    DUPLICATE_INVOICE(false);

    private final boolean repairable;

    DocumentIssueCode(boolean repairable) {
        this.repairable = repairable;
    }

    public boolean repairable() {
        return repairable;
    }
}
