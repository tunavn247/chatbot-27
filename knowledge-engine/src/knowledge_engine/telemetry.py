"""CF-50: OpenTelemetry tracing.

- Luôn dựng TracerProvider (rẻ) để nhận `traceparent` từ platform-api → log có `trace_id` khớp với platform.
- Chỉ xuất span khi có `OTEL_EXPORTER_OTLP_ENDPOINT` / `OTEL_EXPORTER_OTLP_TRACES_ENDPOINT`
  (exporter tự đọc biến chuẩn).
- `OTEL_SERVICE_NAME` mặc định theo tiến trình: `knowledge-engine-api` / `knowledge-engine-worker`.
"""

import os
from collections.abc import Mapping, MutableMapping
from typing import Any

from fastapi import FastAPI
from opentelemetry import context as otel_context
from opentelemetry import trace
from opentelemetry.instrumentation.fastapi import FastAPIInstrumentor
from opentelemetry.instrumentation.httpx import HTTPXClientInstrumentor
from opentelemetry.sdk.resources import SERVICE_NAME, SERVICE_NAMESPACE, Resource
from opentelemetry.sdk.trace import TracerProvider
from opentelemetry.sdk.trace.export import BatchSpanProcessor
from opentelemetry.trace.propagation.tracecontext import TraceContextTextMapPropagator

_configured = False
_propagator = TraceContextTextMapPropagator()


def export_enabled(env: Mapping[str, str] | None = None) -> bool:
    env = os.environ if env is None else env
    return bool(env.get("OTEL_EXPORTER_OTLP_ENDPOINT") or env.get("OTEL_EXPORTER_OTLP_TRACES_ENDPOINT"))


def configure_tracing(default_service_name: str) -> None:
    """Idempotent (create_app có thể được gọi nhiều lần trong test)."""
    global _configured
    if _configured:
        return
    resource = Resource.create(
        {
            SERVICE_NAME: os.environ.get("OTEL_SERVICE_NAME", default_service_name),
            SERVICE_NAMESPACE: "tuna-chatbot",
        }
    )
    provider = TracerProvider(resource=resource)
    if export_enabled():
        from opentelemetry.exporter.otlp.proto.http.trace_exporter import OTLPSpanExporter

        provider.add_span_processor(BatchSpanProcessor(OTLPSpanExporter()))
    trace.set_tracer_provider(provider)
    # Gọi LLM/embedding qua httpx (SDK OpenAI/Anthropic dùng httpx) → span con, thấy được độ trễ từng provider.
    HTTPXClientInstrumentor().instrument()  # type: ignore[no-untyped-call]
    _configured = True


def instrument_app(app: FastAPI) -> None:
    FastAPIInstrumentor.instrument_app(app, excluded_urls="health")


def extract_context(carrier: Mapping[str, str]) -> otel_context.Context:
    """Context cha từ `traceparent` trong job Redis (platform-api ghi kèm)."""
    return _propagator.extract(dict(carrier))


def add_trace_ids(_: Any, __: str, event_dict: MutableMapping[str, Any]) -> MutableMapping[str, Any]:
    """structlog processor: gắn trace_id/span_id của span hiện tại (định dạng hex như platform-api)."""
    ctx = trace.get_current_span().get_span_context()
    if ctx.is_valid:
        event_dict.setdefault("trace_id", format(ctx.trace_id, "032x"))
        event_dict.setdefault("span_id", format(ctx.span_id, "016x"))
    return event_dict
