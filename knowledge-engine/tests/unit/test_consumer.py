"""IngestionConsumer: periodic reclaim, delivery cap → dead-letter (ADR-0006, CF-21). Fake Redis, no network."""

import asyncio
from typing import Any
from uuid import UUID, uuid4

from knowledge_engine.config import Settings
from knowledge_engine.ingestion.consumer import IngestionConsumer

STREAM = "ingestion:jobs"


class FakeRedis:
    def __init__(self, pending: list[tuple[str, dict[str, str] | None, int]]) -> None:
        # message id → (fields | None nếu đã bị xoá khỏi stream, số lần giao TRƯỚC lần claim này)
        self.pending = {mid: (fields, count) for mid, fields, count in pending}
        self.acked: list[str] = []
        self.dead: list[tuple[str, dict[Any, Any]]] = []
        self.autoclaim_calls: list[str] = []

    async def xautoclaim(self, name: str, groupname: str, consumername: str, **kw: Any) -> list[Any]:
        self.autoclaim_calls.append(kw["start_id"])
        page = sorted(m for m in self.pending if m > kw["start_id"] or kw["start_id"] == "0-0")[: kw["count"]]
        entries = []
        for mid in page:
            fields, count = self.pending[mid]
            self.pending[mid] = (fields, count + 1)  # XAUTOCLAIM tăng delivery count
            entries.append([mid, fields])
        cursor = "0-0" if len(page) < kw["count"] else page[-1]
        return [cursor, entries, []]

    async def xpending_range(self, name: str, groupname: str, min: str, max: str, count: int) -> list[dict[str, Any]]:
        _, delivered = self.pending[min]
        return [{"message_id": min, "consumer": "c", "time_since_delivered": 1, "times_delivered": delivered}]

    async def xack(self, name: str, groupname: str, *ids: str) -> int:
        self.acked.extend(ids)
        for mid in ids:
            self.pending.pop(mid, None)
        return len(ids)

    async def xadd(self, name: str, fields: dict[Any, Any], **kw: Any) -> str:
        self.dead.append((name, fields))
        return "1-0"


class FakeService:
    def __init__(self, *, report_ok: bool = True, crash: bool = False) -> None:
        self.processed: list[UUID] = []
        self.failed: list[tuple[UUID, str]] = []
        self.report_ok = report_ok
        self.crash = crash

    async def process(self, document_id: UUID) -> None:
        self.processed.append(document_id)
        if self.crash:
            raise RuntimeError("boom")

    async def mark_failed(self, document_id: UUID, message: str) -> bool:
        self.failed.append((document_id, message))
        return self.report_ok


def consumer(redis: FakeRedis, service: FakeService) -> IngestionConsumer:
    settings = Settings(worker_max_deliveries=3, worker_concurrency=2)
    return IngestionConsumer(redis, service, settings)  # type: ignore[arg-type]


async def drain(c: IngestionConsumer) -> None:
    while c._tasks:
        await asyncio.gather(*list(c._tasks))


async def test_reclaim_retries_under_cap_and_dead_letters_poison_messages() -> None:
    retry_doc, poison_doc = uuid4(), uuid4()
    redis = FakeRedis(
        [
            ("1-0", {"documentId": str(retry_doc)}, 1),  # lần 2 sau claim → xử lý lại
            ("2-0", {"documentId": str(poison_doc)}, 3),  # lần 4 sau claim → dead-letter
            ("3-0", None, 1),  # đã bị XTRIM khỏi stream → bỏ qua
        ]
    )
    service = FakeService()
    c = consumer(redis, service)

    assert await c.reclaim_stale() == 2
    await drain(c)

    assert service.processed == [retry_doc]
    assert service.failed and service.failed[0][0] == poison_doc
    assert "3 lần thử" in service.failed[0][1]
    assert set(redis.acked) == {"1-0", "2-0"}
    [(dead_stream, payload)] = redis.dead
    assert dead_stream == "ingestion:dead"
    assert payload["documentId"] == str(poison_doc)
    assert payload["messageId"] == "2-0" and payload["deliveries"] == "4"


async def test_dead_letter_waits_until_platform_records_failure() -> None:
    redis = FakeRedis([("1-0", {"documentId": str(uuid4())}, 5)])
    c = consumer(redis, FakeService(report_ok=False))
    await c.reclaim_stale()
    assert redis.acked == [] and redis.dead == []  # vẫn trong PEL, lần reclaim sau thử lại


async def test_invalid_document_id_is_dead_lettered_without_platform_call() -> None:
    redis = FakeRedis([("1-0", {"documentId": "not-a-uuid"}, 3)])
    service = FakeService()
    c = consumer(redis, service)
    await c.reclaim_stale()
    assert service.failed == []
    assert redis.acked == ["1-0"] and len(redis.dead) == 1


async def test_crash_leaves_message_pending_and_releases_slot() -> None:
    redis = FakeRedis([("1-0", {"documentId": str(uuid4())}, 1)])
    c = consumer(redis, FakeService(crash=True))
    await c.reclaim_stale()
    await drain(c)
    assert redis.acked == []
    assert "1-0" in redis.pending
    assert c._semaphore._value == 2  # slot được trả lại dù lỗi


async def test_reclaim_pages_through_cursor() -> None:
    redis = FakeRedis([(f"{i:03d}-0", {"documentId": str(uuid4())}, 1) for i in range(1, 121)])
    service = FakeService()
    c = consumer(redis, service)
    assert await c.reclaim_stale() == 120
    await drain(c)
    assert len(service.processed) == 120
    assert redis.autoclaim_calls == ["0-0", "050-0", "100-0"]


class FlakyReadRedis(FakeRedis):
    """XREADGROUP ném lỗi của redis-py (không kế thừa ConnectionError dựng sẵn) rồi mới trả job."""

    def __init__(self, consumer_ref: list[IngestionConsumer], doc: UUID) -> None:
        super().__init__([])
        self.consumer_ref = consumer_ref
        self.doc = doc
        self.reads = 0

    async def xgroup_create(self, *args: Any, **kw: Any) -> bool:
        return True

    async def xreadgroup(self, *args: Any, **kw: Any) -> Any:
        from redis.exceptions import ConnectionError as RedisConnectionError
        from redis.exceptions import TimeoutError as RedisTimeoutError

        self.reads += 1
        if self.reads == 1:
            raise RedisTimeoutError("Timeout reading from redis:6379")
        if self.reads == 2:
            raise RedisConnectionError("Connection reset")
        if self.reads == 3:
            return [[STREAM, [["5-0", {"documentId": str(self.doc)}]]]]
        self.consumer_ref[0].stop()
        return []


async def test_run_survives_redis_timeouts_and_connection_errors(monkeypatch: Any) -> None:
    async def no_sleep(_: float) -> None:
        return None

    monkeypatch.setattr("knowledge_engine.ingestion.consumer.asyncio.sleep", no_sleep)
    doc = uuid4()
    ref: list[IngestionConsumer] = []
    redis = FlakyReadRedis(ref, doc)
    service = FakeService()
    c = consumer(redis, service)
    ref.append(c)

    await asyncio.wait_for(c.run(), timeout=5)

    assert redis.reads == 4
    assert service.processed == [doc]
    assert redis.acked == ["5-0"]


async def test_run_touches_heartbeat_file(monkeypatch: Any, tmp_path: Any) -> None:
    async def no_sleep(_: float) -> None:
        return None

    monkeypatch.setattr("knowledge_engine.ingestion.consumer.asyncio.sleep", no_sleep)
    heartbeat = tmp_path / "worker.heartbeat"
    ref: list[IngestionConsumer] = []
    redis = FlakyReadRedis(ref, uuid4())
    settings = Settings(worker_max_deliveries=3, worker_concurrency=2, worker_heartbeat_file=str(heartbeat))
    c = IngestionConsumer(redis, FakeService(), settings)  # type: ignore[arg-type]
    ref.append(c)

    await asyncio.wait_for(c.run(), timeout=5)

    assert heartbeat.exists()
