from opentelemetry import trace
from opentelemetry.sdk.trace import TracerProvider

from knowledge_engine.telemetry import add_trace_ids, export_enabled, extract_context

TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736"
PARENT_ID = "00f067aa0ba902b7"


def test_export_only_with_endpoint() -> None:
    assert not export_enabled({})
    assert export_enabled({"OTEL_EXPORTER_OTLP_ENDPOINT": "http://jaeger:4318"})
    assert export_enabled({"OTEL_EXPORTER_OTLP_TRACES_ENDPOINT": "http://jaeger:4318/v1/traces"})


def test_job_traceparent_continues_platform_trace_in_logs() -> None:
    tracer = TracerProvider().get_tracer("test")
    parent = extract_context({"traceparent": f"00-{TRACE_ID}-{PARENT_ID}-01", "documentId": "x"})
    with tracer.start_as_current_span("ingestion.process", context=parent) as span:
        event = add_trace_ids(None, "info", {"event": "x"})
        assert event["trace_id"] == TRACE_ID
        assert event["span_id"] == format(span.get_span_context().span_id, "016x")
        assert event["span_id"] != PARENT_ID


def test_no_span_leaves_event_untouched() -> None:
    assert trace.get_current_span().get_span_context().is_valid is False
    assert add_trace_ids(None, "info", {"event": "x"}) == {"event": "x"}
