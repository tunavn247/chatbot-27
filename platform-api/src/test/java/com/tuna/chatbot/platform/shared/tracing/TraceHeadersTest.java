package com.tuna.chatbot.platform.shared.tracing;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.test.simple.SimpleTracer;
import java.util.List;
import org.junit.jupiter.api.Test;

class TraceHeadersTest {

    @Test
    void injectsCurrentSpanContext() {
        SimpleTracer tracer = new SimpleTracer();
        io.micrometer.tracing.propagation.Propagator propagator = new io.micrometer.tracing.propagation.Propagator() {
            @Override
            public List<String> fields() {
                return List.of("traceparent");
            }

            @Override
            public <C> void inject(io.micrometer.tracing.TraceContext context, C carrier, Setter<C> setter) {
                setter.set(carrier, "traceparent", "00-" + context.traceId() + "-" + context.spanId() + "-01");
            }

            @Override
            public <C> Span.Builder extract(C carrier, Getter<C> getter) {
                return Span.Builder.NOOP;
            }
        };
        TraceHeaders headers = new TraceHeaders(tracer, propagator);

        assertThat(headers.current()).as("không có span").isEmpty();
        Span span = tracer.nextSpan().name("upload").start();
        try (Tracer.SpanInScope ignored = tracer.withSpan(span)) {
            assertThat(headers.current())
                    .containsOnlyKeys("traceparent")
                    .containsValue("00-" + span.context().traceId() + "-"
                            + span.context().spanId() + "-01");
        } finally {
            span.end();
        }
    }

    @Test
    void noopWithoutTracing() {
        assertThat(TraceHeaders.noop().current()).isEmpty();
    }
}
