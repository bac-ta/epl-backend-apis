package com.epl.integration.documents;

import java.util.List;

/** Used when no LLM is configured: documents are kept but fail with a clear message (Retry once configured). */
public class UnconfiguredArrivalExtractor implements ArrivalExtractor {

    private final String reason;

    public UnconfiguredArrivalExtractor(String reason) {
        this.reason = reason;
    }

    @Override
    public ExtractedArrival extract(String documentText) {
        throw new ExtractionException("Document reading is not configured: " + reason);
    }

    @Override
    public ExtractedArrival correct(String documentText, ExtractedArrival previous, List<Issue> problems) {
        return extract(documentText);
    }

    @Override
    public String name() {
        return "none";
    }
}
