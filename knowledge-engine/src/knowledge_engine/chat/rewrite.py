from knowledge_engine.chat.prompts import REWRITE_SYSTEM, build_rewrite_message
from knowledge_engine.logging import get_logger
from knowledge_engine.providers.base import ChatMessage, ChatModel, ChatParams, ProviderError, Usage, complete

log = get_logger(__name__)
_HISTORY_TURNS = 6
_MAX_CHARS_PER_TURN = 500


async def rewrite_query(
    llm: ChatModel, model: str, history: list[ChatMessage], query: str, *, raise_errors: bool = False
) -> tuple[str, Usage]:
    """History-aware rewrite into a standalone question. Never fails the run: falls back to the raw query —
    unless ``raise_errors`` (CF-13: caller switches to the backup provider and retries)."""

    if not history:
        return query, Usage()
    lines = [
        f"{'Người dùng' if m.role == 'user' else 'Trợ lý'}: {m.content[:_MAX_CHARS_PER_TURN]}"
        for m in history[-_HISTORY_TURNS:]
    ]
    message = ChatMessage("user", build_rewrite_message("\n".join(lines), query))
    try:
        result = await complete(llm, REWRITE_SYSTEM, [message], ChatParams(model=model, max_tokens=1024))
    except ProviderError as exc:
        if raise_errors:
            raise
        log.warning("rewrite.failed", code=exc.code, error=exc.message)
        return query, Usage()
    candidate = next((line.strip() for line in result.text.splitlines() if line.strip()), "")
    candidate = candidate.strip("\"'“”` ")
    if not candidate or len(candidate) > 1000:
        return query, result.usage
    return candidate, result.usage
