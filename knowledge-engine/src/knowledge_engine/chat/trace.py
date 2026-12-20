"""CF-34: trace từng bước của một chat run — gửi kèm event `done`/`error`, platform lưu theo tin nhắn.

Chỉ chứa số liệu & trích đoạn của chính workspace; KHÔNG chứa prompt hệ thống đầy đủ hay API key.
"""

import time
from typing import Any

TRACE_VERSION = 1


class RunTrace:
    def __init__(self) -> None:
        self.steps: list[dict[str, Any]] = []

    @staticmethod
    def clock() -> float:
        return time.perf_counter()

    def add(self, name: str, started: float, **detail: Any) -> None:
        self.steps.append({"name": name, "ms": int((time.perf_counter() - started) * 1000), **detail})

    def to_wire(self) -> dict[str, Any]:
        return {"version": TRACE_VERSION, "steps": self.steps}
