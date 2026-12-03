package com.epl.integration.configurations;

import com.anthropic.client.okhttp.AnthropicOkHttpClient;
import com.epl.integration.documents.ArrivalExtractor;
import com.epl.integration.documents.ClaudeArrivalExtractor;
import com.epl.integration.documents.DocumentGraph;
import com.epl.integration.documents.DocumentReader;
import com.epl.integration.documents.DraftChecker;
import com.epl.integration.documents.GrpcIntakeBackends;
import com.epl.integration.documents.IntakeBackends;
import com.epl.integration.documents.OllamaArrivalExtractor;
import com.epl.integration.documents.UnconfiguredArrivalExtractor;
import com.epl.integration.services.DocumentProcessor;
import com.epl.integration.services.DocumentStore;
import com.epl.integration.services.DocumentWorkflow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Locale;

/** Document intake: reader, LLM extractor (by epl.integration.documents.llm.provider), checks, graph, workers. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(DocumentIntakeProperties.class)
public class DocumentIntakeConfiguration {

    private static final Logger logger = LoggerFactory.getLogger(DocumentIntakeConfiguration.class);

    @ConditionalOnMissingBean
    @Bean
    public ArrivalExtractor arrivalExtractor(DocumentIntakeProperties properties) {
        var llm = properties.llm();
        return switch (llm.provider().toLowerCase(Locale.ROOT)) {
            case "claude" -> {
                var claude = llm.claude();
                if (claude.apiKey() == null || claude.apiKey().isBlank()) {
                    logger.warn("Document intake: no ANTHROPIC_API_KEY; documents will fail until one is set");
                    yield new UnconfiguredArrivalExtractor("set ANTHROPIC_API_KEY, or DOCUMENT_LLM_PROVIDER=ollama");
                }
                var client = AnthropicOkHttpClient.builder()
                        .apiKey(claude.apiKey())
                        .timeout(claude.timeout())
                        .maxRetries(claude.maxRetries())
                        .build();
                logger.info("Document intake: Claude {} (effort {})", claude.model(), claude.effort());
                yield new ClaudeArrivalExtractor(client, claude.model(), claude.effort(), claude.maxTokens());
            }
            case "ollama" -> {
                var ollama = llm.ollama();
                logger.info("Document intake: Ollama {} at {}", ollama.model(), ollama.baseUrl());
                yield new OllamaArrivalExtractor(ollama.baseUrl(), ollama.model(), ollama.contextTokens(), ollama.timeout());
            }
            case "none" -> new UnconfiguredArrivalExtractor("DOCUMENT_LLM_PROVIDER=none");
            default -> throw new IllegalStateException("epl.integration.documents.llm.provider must be claude, ollama or none, not "
                    + llm.provider());
        };
    }

    @ConditionalOnMissingBean
    @Bean
    public IntakeBackends intakeBackends(DocumentIntakeProperties properties) {
        return new GrpcIntakeBackends(properties.masterdataTarget(), properties.inboundTarget(), properties.deadline());
    }

    @Bean
    public DraftChecker draftChecker(DocumentIntakeProperties properties) {
        return new DraftChecker(properties.defaultTransactionKind());
    }

    @Bean
    public DocumentGraph documentGraph(DocumentIntakeProperties properties, ArrivalExtractor extractor, DraftChecker checker) {
        return new DocumentGraph(new DocumentReader(properties.maxTextChars()), extractor, checker, properties.maxCorrections());
    }

    @Bean
    public DocumentProcessor documentProcessor(DocumentStore store, DocumentGraph graph, IntakeBackends backends,
                                               DocumentIntakeProperties properties) {
        return new DocumentProcessor(store, graph, backends, properties.concurrency(), properties.queueCapacity());
    }

    @Bean
    public DocumentWorkflow documentWorkflow(DocumentStore store, DocumentProcessor processor, DraftChecker checker,
                                             IntakeBackends backends, DocumentIntakeProperties properties) {
        return new DocumentWorkflow(store, processor, checker, backends, properties);
    }
}
