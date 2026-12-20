package com.tuna.chatbot.platform.engine;

import static org.assertj.core.api.Assertions.assertThat;

import com.tuna.chatbot.platform.engine.EngineContracts.SseEvent;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class SseLineParserTest {

    private static List<SseEvent> parse(String... lines) {
        SseLineParser parser = new SseLineParser();
        List<SseEvent> events = new ArrayList<>();
        for (String line : lines) {
            parser.accept(line).ifPresent(events::add);
        }
        parser.finish().ifPresent(events::add);
        return events;
    }

    @Test
    void parsesNamedEventsSeparatedByBlankLines() {
        List<SseEvent> events = parse(
                "event: run_started",
                "data: {\"runId\":\"1\"}",
                "",
                "event: token",
                "data: {\"delta\":\"Xin \"}",
                "",
                "event: done",
                "data: {\"status\":\"COMPLETED\"}",
                "");

        assertThat(events).extracting(SseEvent::event).containsExactly("run_started", "token", "done");
        assertThat(events.get(1).data()).isEqualTo("{\"delta\":\"Xin \"}");
    }

    @Test
    void joinsMultiLineDataAndIgnoresCommentsAndUnknownFields() {
        List<SseEvent> events = parse(": keep-alive", "id: 7", "event: x", "data: a", "data:b", "retry: 10", "");

        assertThat(events).containsExactly(new SseEvent("x", "a\nb"));
    }

    @Test
    void defaultsEventNameAndFlushesTrailingEventWithoutBlankLine() {
        List<SseEvent> events = parse("data: {}", "", "event: done", "data: {\"ok\":true}");

        assertThat(events).containsExactly(new SseEvent("message", "{}"), new SseEvent("done", "{\"ok\":true}"));
    }

    @Test
    void blankLineWithoutDataEmitsNothing() {
        assertThat(parse("event: lonely", "", "")).isEmpty();
    }
}
