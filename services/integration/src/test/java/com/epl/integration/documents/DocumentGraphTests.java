package com.epl.integration.documents;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import static com.epl.integration.documents.FakeLookups.arrival;
import static com.epl.integration.documents.FakeLookups.line;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The pipeline's routing: when the LLM is asked again, and when it stops. */
class DocumentGraphTests {

    private static final byte[] CSV = "Item,Qty\nA-1,100\nA-2,50\nTotal,150\n".getBytes(StandardCharsets.UTF_8);

    private final FakeLookups masters = new FakeLookups().product("P001", "Bolt").product("P002", "Nut");

    @Test
    void misreadingIsCorrectedThenTheRunEnds() {
        var extractor = new ScriptedExtractor(
                arrival("2026-12-10", "150", line("A-1", "P001", "100")),                              // missed a line
                arrival("2026-12-10", "150", line("A-1", "P001", "100"), line("A-2", "P002", "50")));
        var state = graph(extractor, 2).run(input(CSV));

        assertThat(state.issues()).isEmpty();
        assertThat(state.draft().orElseThrow().getLinesCount()).isEqualTo(2);
        assertThat(state.llmCalls()).isEqualTo(2);
        assertThat(state.corrections()).isEqualTo(1);
        assertThat(extractor.problemsSent.getFirst()).extracting(Issue::code).containsExactly(DocumentIssueCode.TOTAL_MISMATCH);
        assertThat(state.trace()).hasSize(5).first().asString().startsWith("read:");
    }

    @Test
    void correctionsStopAtTheLimit() {
        var wrong = arrival("2026-12-10", "150", line("A-1", "P001", "100"));
        var extractor = new ScriptedExtractor(wrong, wrong, wrong, wrong);
        var state = graph(extractor, 2).run(input(CSV));

        assertThat(state.llmCalls()).isEqualTo(3);
        assertThat(state.issues()).extracting(Issue::code).containsExactly(DocumentIssueCode.TOTAL_MISMATCH);
    }

    @Test
    void problemsTheLlmCannotFixGoStraightToTheReviewer() {
        var extractor = new ScriptedExtractor(arrival("2026-12-10", "", line("ZZ-9", "", "100")));
        var state = graph(extractor, 2).run(input(CSV));

        assertThat(state.llmCalls()).isEqualTo(1);
        assertThat(state.issues()).extracting(Issue::code).containsExactly(DocumentIssueCode.PRODUCT_UNKNOWN);
    }

    @Test
    void failuresOfAStepAreThrownAsThemselves() {
        var extractor = new ScriptedExtractor();
        assertThatThrownBy(() -> graph(extractor, 2).run(input(new byte[]{(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0})))
                .isInstanceOf(DocumentReader.DocumentReadException.class);
        assertThatThrownBy(() -> graph(extractor, 2).run(input(CSV)))
                .isInstanceOf(ArrivalExtractor.ExtractionException.class).hasMessage("script ended");
    }

    private DocumentGraph graph(ArrivalExtractor extractor, int maxCorrections) {
        return new DocumentGraph(new DocumentReader(10_000), extractor, new DraftChecker("010"), maxCorrections);
    }

    private DocumentGraph.Input input(byte[] content) {
        return new DocumentGraph.Input("doc-1", "list.csv", content, masters.lookups());
    }

    /** Answers from a script; records the problems it was told about. */
    static final class ScriptedExtractor implements ArrivalExtractor {

        final Deque<ExtractedArrival> answers;
        final List<List<Issue>> problemsSent = new ArrayList<>();

        ScriptedExtractor(ExtractedArrival... answers) {
            this.answers = new ArrayDeque<>(List.of(answers));
        }

        @Override
        public ExtractedArrival extract(String documentText) {
            if (answers.isEmpty()) {
                throw new ExtractionException("script ended");
            }
            return answers.pop();
        }

        @Override
        public ExtractedArrival correct(String documentText, ExtractedArrival previous, List<Issue> problems) {
            problemsSent.add(problems);
            return extract(documentText);
        }

        @Override
        public String name() {
            return "script";
        }
    }
}
