package com.epl.integration.documents;

import com.anthropic.client.AnthropicClient;
import com.anthropic.core.JsonSchemaLocalValidation;
import com.anthropic.errors.AnthropicInvalidDataException;
import com.anthropic.errors.AnthropicIoException;
import com.anthropic.errors.AnthropicServiceException;
import com.anthropic.errors.BadRequestException;
import com.anthropic.errors.RateLimitException;
import com.anthropic.errors.UnauthorizedException;
import com.anthropic.models.messages.CacheControlEphemeral;
import com.anthropic.models.messages.ContentBlockParam;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.OutputConfig;
import com.anthropic.models.messages.StopReason;
import com.anthropic.models.messages.StructuredOutputConfig;
import com.anthropic.models.messages.TextBlockParam;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

/**
 * Extraction with the Claude API: structured outputs constrain the answer to the {@link ExtractedArrival}
 * schema (checked again locally by the SDK), no tools. The document block is cached, so a correction re-reads
 * it from the cache. Retries of rate limits / overload / 5xx are the SDK's ({@code maxRetries}).
 */
public class ClaudeArrivalExtractor implements ArrivalExtractor {

    private static final Logger logger = LoggerFactory.getLogger(ClaudeArrivalExtractor.class);

    private final AnthropicClient client;
    private final String model;
    private final OutputConfig.Effort effort;
    private final long maxTokens;

    public ClaudeArrivalExtractor(AnthropicClient client, String model, String effort, long maxTokens) {
        this.client = client;
        this.model = model;
        this.effort = OutputConfig.Effort.of(effort);
        this.maxTokens = maxTokens;
    }

    @Override
    public ExtractedArrival extract(String documentText) {
        return call(documentText, ExtractionPrompts.extractInstruction());
    }

    @Override
    public ExtractedArrival correct(String documentText, ExtractedArrival previous, List<Issue> problems) {
        return call(documentText, ExtractionPrompts.correctInstruction(previous, problems));
    }

    @Override
    public String name() {
        return "claude:" + model;
    }

    private ExtractedArrival call(String documentText, String instruction) {
        var params = MessageCreateParams.builder()
                .model(model)
                .maxTokens(maxTokens)
                .system(ExtractionPrompts.SYSTEM)
                .outputConfig(StructuredOutputConfig.<ExtractedArrival>builder()
                        .format(ExtractedArrival.class, JsonSchemaLocalValidation.YES)
                        .effort(effort)
                        .build())
                .addUserMessageOfContentBlockParams(List.of(
                        ContentBlockParam.ofText(TextBlockParam.builder()
                                .text(ExtractionPrompts.document(documentText))
                                .cacheControl(CacheControlEphemeral.builder().build())
                                .build()),
                        ContentBlockParam.ofText(TextBlockParam.builder().text(instruction).build())))
                .build();
        try {
            var message = client.messages().create(params);
            var usage = message.usage();
            logger.info("Claude {}: in={} cache_write={} cache_read={} out={}", model, usage.inputTokens(),
                    usage.cacheCreationInputTokens().orElse(0L), usage.cacheReadInputTokens().orElse(0L),
                    usage.outputTokens());
            var stop = message.stopReason().orElse(null);
            if (StopReason.REFUSAL.equals(stop)) {
                throw new ExtractionException("The model declined to read this document");
            }
            if (StopReason.MAX_TOKENS.equals(stop)) {
                throw new ExtractionException("The document has too many lines to read at once; split it into several files");
            }
            return message.content().stream()
                    .flatMap(block -> block.text().stream())
                    .findFirst()
                    .map(text -> text.text())
                    .orElseThrow(() -> new ExtractionException("The model returned no reading"));
        } catch (UnauthorizedException e) {
            throw new ExtractionException("The Claude API key is not valid (ANTHROPIC_API_KEY)", e);
        } catch (RateLimitException e) {
            throw new ExtractionException("The Claude API is rate limited; retry the document later", e);
        } catch (BadRequestException e) {
            throw new ExtractionException("The Claude API refused the request: " + e.getMessage(), e);
        } catch (AnthropicServiceException e) {
            throw new ExtractionException("The Claude API failed (" + e.statusCode() + "); retry the document later", e);
        } catch (AnthropicIoException e) {
            throw new ExtractionException("The Claude API cannot be reached; retry the document later", e);
        } catch (AnthropicInvalidDataException e) {
            throw new ExtractionException("The model's answer does not match the expected form", e);
        }
    }
}
