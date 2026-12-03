package com.epl.integration.documents;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OllamaArrivalExtractorTests {

    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void schemaFollowsTheRecord() {
        var schema = OllamaArrivalExtractor.schemaOf(ExtractedArrival.class);
        var names = Arrays.stream(ExtractedArrival.class.getRecordComponents()).map(c -> c.getName()).toList();

        assertThat(schema.get("additionalProperties").asBoolean()).isFalse();
        assertThat(schema.get("required")).extracting(node -> node.asText()).containsExactlyElementsOf(names);
        assertThat(schema.at("/properties/scheduledDate/description").asText()).contains("yyyy-MM-dd");
        assertThat(schema.at("/properties/lines/items/properties/quantityPieces/type").asText()).isEqualTo("string");
        assertThat(schema.at("/properties/lines/items/required")).hasSize(ExtractedArrival.Line.class.getRecordComponents().length);
    }

    @Test
    void sendsTheSchemaAndReadsTheAnswer() throws IOException {
        var request = new AtomicReference<String>();
        start(200, """
                {"message":{"role":"assistant","content":"{\\"scheduledDate\\":\\"2026-12-10\\",\\"invoiceNo\\":\\"INV-9\\",\\"lines\\":[{\\"supplierProductCode\\":\\"A-1\\",\\"quantityPieces\\":\\"5\\"}]}"},"done_reason":"stop"}
                """, request);

        var extracted = extractor().extract("row 1: A-1 | 5");

        assertThat(extracted.invoiceNo()).isEqualTo("INV-9");
        assertThat(extracted.poNo()).isNull();
        assertThat(extracted.lines()).singleElement().extracting(ExtractedArrival.Line::quantityPieces).isEqualTo("5");
        assertThat(request.get()).contains("\"format\":{\"type\":\"object\"").contains("<document>\\nrow 1: A-1 | 5\\n</document>")
                .contains("\"temperature\":0");
    }

    @Test
    void truncatedOrFailedAnswersAreExtractionErrors() throws IOException {
        start(200, "{\"message\":{\"content\":\"{\\\"lines\\\":[\"},\"done_reason\":\"length\"}", new AtomicReference<>());
        assertThatThrownBy(() -> extractor().extract("x")).isInstanceOf(ArrivalExtractor.ExtractionException.class)
                .hasMessageContaining("too many lines");
        stop();
        start(500, "{\"error\":\"model not found\"}", new AtomicReference<>());
        assertThatThrownBy(() -> extractor().extract("x")).isInstanceOf(ArrivalExtractor.ExtractionException.class)
                .hasMessageContaining("500").hasMessageContaining("model not found");
    }

    private OllamaArrivalExtractor extractor() {
        return new OllamaArrivalExtractor("http://localhost:" + server.getAddress().getPort() + "/", "test-model",
                8192, Duration.ofSeconds(5));
    }

    private void start(int status, String body, AtomicReference<String> request) throws IOException {
        server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
        server.createContext("/api/chat", exchange -> {
            request.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            var bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }
}
