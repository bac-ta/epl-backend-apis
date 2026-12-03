package com.epl.integration.configurations;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.util.unit.DataSize;

import java.time.Duration;

/**
 * Settings under {@code epl.integration.documents} (document intake, see application.yml).
 *
 * @param maxFileSize            largest file accepted
 * @param maxTextChars           longest text read from a file; a longer document is refused, never cut
 * @param maxCorrections         times the LLM may read a document again to fix what the checks found
 * @param concurrency            documents read at the same time (LLM calls in flight)
 * @param queueCapacity          documents waiting; when full, a submission fails with "retry later"
 * @param staleAfter             a document PROCESSING longer than this may be retried (the service stopped)
 * @param defaultTransactionKind transaction kind of new drafts ('' = the reviewer chooses)
 * @param masterdataTarget       gRPC target of masterdata (products)
 * @param inboundTarget          gRPC target of inbound (duplicates, creating the arrival)
 * @param deadline               per call to masterdata / inbound
 */
@ConfigurationProperties("epl.integration.documents")
public record DocumentIntakeProperties(
        @DefaultValue("10MB") DataSize maxFileSize,
        @DefaultValue("200000") int maxTextChars,
        @DefaultValue("2") int maxCorrections,
        @DefaultValue("2") int concurrency,
        @DefaultValue("50") int queueCapacity,
        @DefaultValue("15m") Duration staleAfter,
        @DefaultValue("") String defaultTransactionKind,
        @DefaultValue("dns:///localhost:9102") String masterdataTarget,
        @DefaultValue("dns:///localhost:9103") String inboundTarget,
        @DefaultValue("10s") Duration deadline,
        @DefaultValue Llm llm) {

    /**
     * @param provider claude, ollama or none (documents are kept and fail until one is configured)
     */
    public record Llm(@DefaultValue("claude") String provider,
                      @DefaultValue Claude claude,
                      @DefaultValue Ollama ollama) {
    }

    /**
     * @param apiKey     ANTHROPIC_API_KEY; empty = not configured
     * @param model      Claude model id
     * @param effort     low, medium, high, xhigh or max
     * @param maxTokens  longest answer (one reading of the whole document)
     * @param timeout    per request
     * @param maxRetries SDK retries of rate limits, overload and 5xx
     */
    public record Claude(String apiKey,
                         @DefaultValue("claude-opus-5-5") String model,
                         @DefaultValue("medium") String effort,
                         @DefaultValue("16000") long maxTokens,
                         @DefaultValue("3m") Duration timeout,
                         @DefaultValue("2") int maxRetries) {
    }

    public record Ollama(@DefaultValue("http://localhost:11434") String baseUrl,
                         @DefaultValue("qwen2.5:14b") String model,
                         @DefaultValue("32768") int contextTokens,
                         @DefaultValue("10m") Duration timeout) {
    }
}
