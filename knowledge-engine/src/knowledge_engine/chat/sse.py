import json
from collections.abc import AsyncIterator
from typing import Any

from knowledge_engine.logging import get_logger

log = get_logger(__name__)


def encode_event(event: str, data: dict[str, Any]) -> str:
    return f"event: {event}\ndata: {json.dumps(data, ensure_ascii=False, separators=(',', ':'))}\n\n"


async def to_sse(events: AsyncIterator[tuple[str, dict[str, Any]]]) -> AsyncIterator[str]:
    """Encode events; any unexpected exception becomes a terminal `error` event (the 200 is already sent)."""

    try:
        async for event, data in events:
            yield encode_event(event, data)
    except Exception:
        log.exception("chat.unexpected_error")
        yield encode_event("error", {"code": "internal_error", "message": "Lỗi nội bộ khi xử lý câu hỏi"})
