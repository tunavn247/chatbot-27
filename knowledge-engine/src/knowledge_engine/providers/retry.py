import asyncio
import random
from collections.abc import Awaitable, Callable

from knowledge_engine.providers.base import ProviderError


def backoff_seconds(attempt: int, base: float = 0.5, cap: float = 8.0) -> float:
    """Exponential backoff with full jitter."""
    return random.uniform(0, min(cap, base * (2**attempt)))


async def with_retries[T](fn: Callable[[], Awaitable[T]], max_retries: int) -> T:
    """Retry `fn` on retryable ProviderError (429/5xx/network)."""

    attempt = 0
    while True:
        try:
            return await fn()
        except ProviderError as exc:
            if not exc.retryable or attempt >= max_retries:
                raise
            await asyncio.sleep(backoff_seconds(attempt))
            attempt += 1
