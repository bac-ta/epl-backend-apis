package com.epl.integration.documents;

import org.bsc.langgraph4j.CompileConfig;
import org.bsc.langgraph4j.CompiledGraph;
import org.bsc.langgraph4j.GraphInput;
import org.bsc.langgraph4j.GraphRunnerException;
import org.bsc.langgraph4j.GraphStateException;
import org.bsc.langgraph4j.RunnableConfig;
import org.bsc.langgraph4j.StateGraph;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

import static org.bsc.langgraph4j.GraphDefinition.END;
import static org.bsc.langgraph4j.GraphDefinition.START;
import static org.bsc.langgraph4j.action.AsyncEdgeAction.edge_async;
import static org.bsc.langgraph4j.action.AsyncNodeAction.node_async;

/**
 * The document intake pipeline as a LangGraph4j graph (same shape as landingpage-multi-agents: workers plus a
 * deterministic router, a code-only gate, a bounded correction loop):
 * <pre>
 * START -> read -> extract -> check --(route)--> END          no problem an LLM can fix, or no corrections left
 *                               ^          \--> correct       a repairable problem and corrections left
 *                               \______________/
 * </pre>
 * <ul>
 *     <li>read: the file as text (code),</li>
 *     <li>extract / correct: the LLM fills {@link ExtractedArrival} (no tools, document passed as data),</li>
 *     <li>check: {@link DraftChecker}, the gate (code, masters through the user's access),</li>
 *     <li>route: the orchestrator, by rules only.</li>
 * </ul>
 * The run always ends with a draft for a person to review: nothing is registered here.
 */
public class DocumentGraph {

    static final String READ = "read";
    static final String EXTRACT = "extract";
    static final String CHECK = "check";
    static final String CORRECT = "correct";

    private final DocumentReader reader;
    private final ArrivalExtractor extractor;
    private final DraftChecker checker;
    private final int maxCorrections;

    public DocumentGraph(DocumentReader reader, ArrivalExtractor extractor, DraftChecker checker, int maxCorrections) {
        this.reader = reader;
        this.extractor = extractor;
        this.checker = checker;
        this.maxCorrections = maxCorrections;
    }

    /** What one run needs besides the state: the document and the lookups as its user. */
    public record Input(String documentId, String fileName, byte[] content, DraftChecker.Lookups lookups) {
    }

    /** The final state; a failure of a step is thrown (unwrapped from the graph's future). */
    public DocumentState run(Input input) {
        CompiledGraph<DocumentState> graph;
        try {
            graph = build(input).compile(CompileConfig.builder()
                    // read, extract, then check + correct per round; the router stops long before
                    .recursionLimit(4 + 2 * (maxCorrections + 1))
                    .build());
        } catch (GraphStateException e) {
            throw new IllegalStateException("Invalid document graph", e);
        }
        try {
            return graph.invoke(GraphInput.args(Map.of()), RunnableConfig.builder().build())
                    .orElseThrow(() -> new IllegalStateException("The document graph ended without a state"));
        } catch (CompletionException e) {
            throw unwrap(e);
        }
    }

    /** The router: decides the next step from the state alone. */
    String route(DocumentState state) {
        var repairable = state.issues().stream().anyMatch(Issue::repairable);
        return repairable && state.corrections() < maxCorrections ? CORRECT : END;
    }

    private StateGraph<DocumentState> build(Input input) throws GraphStateException {
        return new StateGraph<DocumentState>(DocumentState.SCHEMA, DocumentState::new)
                .addNode(READ, node_async(state -> {
                    var text = reader.read(input.fileName(), input.content());
                    return Map.of(DocumentState.TEXT, text,
                            DocumentState.TRACE, List.of("read: " + text.length() + " characters"));
                }))
                .addNode(EXTRACT, node_async(state -> {
                    var extracted = extractor.extract(state.text());
                    return Map.of(DocumentState.EXTRACTED, extracted,
                            DocumentState.LLM_CALLS, state.llmCalls() + 1,
                            DocumentState.TRACE, List.of("extract (" + extractor.name() + "): "
                                    + extracted.lines().size() + " line(s)"));
                }))
                .addNode(CHECK, node_async(state -> {
                    var checked = checker.fromExtraction(input.documentId(), state.extracted().orElseThrow(), input.lookups());
                    var errors = checked.issues().stream().filter(Issue::blocking).count();
                    return Map.of(DocumentState.DRAFT, checked.draft(),
                            DocumentState.ISSUES, checked.issues(),
                            DocumentState.TRACE, List.of("check: " + errors + " error(s), "
                                    + (checked.issues().size() - errors) + " warning(s), "
                                    + checked.repairable().size() + " for the LLM"));
                }))
                .addNode(CORRECT, node_async(state -> {
                    var problems = state.issues().stream().filter(Issue::repairable).toList();
                    var corrected = extractor.correct(state.text(), state.extracted().orElseThrow(), problems);
                    return Map.of(DocumentState.EXTRACTED, corrected,
                            DocumentState.LLM_CALLS, state.llmCalls() + 1,
                            DocumentState.CORRECTIONS, state.corrections() + 1,
                            DocumentState.TRACE, List.of("correct #" + (state.corrections() + 1) + ": "
                                    + problems.size() + " problem(s) sent back"));
                }))
                .addEdge(START, READ)
                .addEdge(READ, EXTRACT)
                .addEdge(EXTRACT, CHECK)
                .addConditionalEdges(CHECK, edge_async(this::route), Map.of(CORRECT, CORRECT, END, END))
                .addEdge(CORRECT, CHECK);
    }

    /** The step's own exception, out of the future / runner wrappers LangGraph4j puts around it. */
    private static RuntimeException unwrap(Throwable e) {
        var cause = e;
        while ((cause instanceof CompletionException || cause instanceof ExecutionException
                || cause instanceof GraphRunnerException) && cause.getCause() != null) {
            cause = cause.getCause();
        }
        return cause instanceof RuntimeException runtime ? runtime : new IllegalStateException(cause);
    }
}
