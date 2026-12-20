package com.tuna.chatbot.platform.shared.tracing;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * CF-50: header W3C trace context ({@code traceparent}, {@code tracestate}) của span hiện tại — gắn vào request tới
 * knowledge-engine (java.net.http không được tự instrument) và vào job Redis để worker nối tiếp cùng trace.
 */
@Component
public class TraceHeaders {

    private static final TraceHeaders NOOP = new TraceHeaders((Tracer) null, (Propagator) null);

    private final Tracer tracer;
    private final Propagator propagator;

    @Autowired
    public TraceHeaders(ObjectProvider<Tracer> tracer, ObjectProvider<Propagator> propagator) {
        this(tracer.getIfAvailable(), propagator.getIfAvailable());
    }

    TraceHeaders(Tracer tracer, Propagator propagator) {
        this.tracer = tracer;
        this.propagator = propagator;
    }

    public static TraceHeaders noop() {
        return NOOP;
    }

    /** Rỗng nếu không có tracing hoặc không có span hiện tại. */
    public Map<String, String> current() {
        if (tracer == null || propagator == null) {
            return Map.of();
        }
        Span span = tracer.currentSpan();
        if (span == null) {
            return Map.of();
        }
        Map<String, String> headers = new LinkedHashMap<>();
        propagator.inject(span.context(), headers, Map::put);
        return headers;
    }
}
