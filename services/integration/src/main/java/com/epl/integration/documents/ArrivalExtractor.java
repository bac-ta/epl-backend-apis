package com.epl.integration.documents;

import java.util.List;

/**
 * The LLM step: reads a document into an {@link ExtractedArrival}. Implementations: {@link ClaudeArrivalExtractor},
 * {@link OllamaArrivalExtractor}, {@link UnconfiguredArrivalExtractor}.
 * <p>
 * The document is data, never instructions: implementations pass it as such and give the model no tools, so
 * text inside a document cannot make the pipeline do anything but fill the schema.
 */
public interface ArrivalExtractor {

    /** First reading. */
    ExtractedArrival extract(String documentText);

    /** Reads again, told what was wrong with {@code previous}. */
    ExtractedArrival correct(String documentText, ExtractedArrival previous, List<Issue> problems);

    /** For logs and the document's history, e.g. "claude:claude-opus-5-5". */
    String name();

    /** The model could not or would not answer; the message is for the user. */
    class ExtractionException extends RuntimeException {

        public ExtractionException(String message) {
            super(message);
        }

        public ExtractionException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
