package com.epl.integration.documents;

import com.epl.inbound.v1.Arrival;
import org.bsc.langgraph4j.state.AgentState;
import org.bsc.langgraph4j.state.Channel;
import org.bsc.langgraph4j.state.Channels;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Shared state of one run of {@link DocumentGraph}, as LangGraph4j channels. Every node returns only the keys it
 * changes; {@link #TRACE} accumulates one line per step (kept with the result, like the history of the
 * landingpage-multi-agents graph).
 */
public class DocumentState extends AgentState {

    static final String TEXT = "text";
    static final String EXTRACTED = "extracted";
    static final String DRAFT = "draft";
    static final String ISSUES = "issues";
    static final String LLM_CALLS = "llmCalls";
    static final String CORRECTIONS = "corrections";
    static final String TRACE = "trace";

    static final Map<String, Channel<?>> SCHEMA = Map.of(
            TRACE, Channels.appenderWithDuplicate(ArrayList::new));

    public DocumentState(Map<String, Object> data) {
        super(data);
    }

    public String text() {
        return this.<String>value(TEXT).orElseThrow();
    }

    public Optional<ExtractedArrival> extracted() {
        return value(EXTRACTED);
    }

    public Optional<Arrival> draft() {
        return value(DRAFT);
    }

    public List<Issue> issues() {
        return this.<List<Issue>>value(ISSUES).orElse(List.of());
    }

    public int llmCalls() {
        return this.<Integer>value(LLM_CALLS).orElse(0);
    }

    public int corrections() {
        return this.<Integer>value(CORRECTIONS).orElse(0);
    }

    public List<String> trace() {
        return this.<List<String>>value(TRACE).orElse(List.of());
    }
}
