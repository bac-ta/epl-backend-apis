package com.epl.integration.documents;

import com.fasterxml.jackson.annotation.JsonPropertyDescription;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;

/**
 * Extraction with a local Ollama model, for documents that may not leave the company's infrastructure.
 * {@code /api/chat} with {@code format} = the JSON schema of {@link ExtractedArrival}, generated from the record
 * itself so it cannot drift from the Claude extractor's. Temperature 0: the same document reads the same way.
 */
public class OllamaArrivalExtractor implements ArrivalExtractor {

    private static final ObjectMapper JSON = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private final HttpClient http;
    private final URI chatUri;
    private final String model;
    private final int contextTokens;
    private final Duration timeout;
    private final JsonNode schema = schemaOf(ExtractedArrival.class);

    public OllamaArrivalExtractor(String baseUrl, String model, int contextTokens, Duration timeout) {
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        this.chatUri = URI.create(baseUrl.replaceAll("/+$", "") + "/api/chat");
        this.model = model;
        this.contextTokens = contextTokens;
        this.timeout = timeout;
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
        return "ollama:" + model;
    }

    private ExtractedArrival call(String documentText, String instruction) {
        var body = JSON.createObjectNode()
                .put("model", model)
                .put("stream", false)
                .set("format", schema);
        ((ObjectNode) body).set("options", JSON.createObjectNode().put("temperature", 0).put("num_ctx", contextTokens));
        var messages = ((ObjectNode) body).putArray("messages");
        messages.addObject().put("role", "system").put("content", ExtractionPrompts.SYSTEM);
        messages.addObject().put("role", "user")
                .put("content", ExtractionPrompts.document(documentText) + "\n\n" + instruction);

        HttpResponse<String> response;
        try {
            response = http.send(HttpRequest.newBuilder(chatUri)
                            .timeout(timeout)
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new ExtractionException("Ollama cannot be reached at " + chatUri + "; retry the document later", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ExtractionException("Reading the document was interrupted", e);
        }
        if (response.statusCode() != 200) {
            throw new ExtractionException("Ollama answered " + response.statusCode() + ": " + abbreviate(response.body()));
        }
        try {
            var answer = JSON.readTree(response.body());
            if ("length".equals(answer.path("done_reason").asText())) {
                throw new ExtractionException("The document has too many lines to read at once; split it into several files");
            }
            return JSON.readValue(answer.path("message").path("content").asText(), ExtractedArrival.class);
        } catch (IOException e) {
            throw new ExtractionException("The model's answer does not match the expected form", e);
        }
    }

    /** JSON schema of a record of strings and lists of such records, with the {@link JsonPropertyDescription}s. */
    static ObjectNode schemaOf(Class<?> type) {
        var schema = JSON.createObjectNode().put("type", "object").put("additionalProperties", false);
        var properties = schema.putObject("properties");
        var required = schema.putArray("required");
        for (RecordComponent component : type.getRecordComponents()) {
            var property = typeSchema(component.getGenericType());
            var description = component.getAccessor().getAnnotation(JsonPropertyDescription.class);
            if (description == null) {
                description = component.getAnnotation(JsonPropertyDescription.class);
            }
            if (description != null) {
                property.put("description", description.value());
            }
            properties.set(component.getName(), property);
            required.add(component.getName());
        }
        return schema;
    }

    private static ObjectNode typeSchema(Type type) {
        if (type == String.class) {
            return JSON.createObjectNode().put("type", "string");
        }
        if (type instanceof ParameterizedType list && list.getRawType() == List.class) {
            var items = list.getActualTypeArguments()[0];
            var array = JSON.createObjectNode().put("type", "array");
            array.set("items", items instanceof Class<?> item && item.isRecord() ? schemaOf(item) : typeSchema(items));
            return array;
        }
        if (type instanceof Class<?> record && record.isRecord()) {
            return schemaOf(record);
        }
        throw new IllegalArgumentException("No JSON schema for " + type);
    }

    private static String abbreviate(String text) {
        return text.length() <= 300 ? text : text.substring(0, 300) + "…";
    }
}
