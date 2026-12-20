"""Redis Streams consumer for `ingestion:jobs` — ADR-0006.

- Consumer group, ACK only after processing (at-least-once; the pipeline is idempotent).
- Every `worker_reclaim_interval_seconds`: XAUTOCLAIM messages idle > `worker_claim_idle_ms` (crashed worker).
- A message delivered more than `worker_max_deliveries` times is a poison message: report FAILED to platform-api,
  copy it to the dead-letter stream, ACK.
- CF-23: field `type` chọn loại job — không có / `ingest`: `documentId` (job cũ giữ nguyên); `reembed`:
  `knowledgeBaseId` + `reembedId`; `purge_embedding`: `knowledgeBaseId` + `workspaceId` + `model` + `dimensions`;
  CF-24 `document_metadata`: `documentId` + `knowledgeBaseId` (dead-letter chỉ ghi log — không có trạng thái để báo).
  Job nhúng lại chạy lâu nên tự "chạm" message (XCLAIM JUSTID — không tăng số lần giao) để không bị reclaim.
"""

import asyncio
import os
import socket
from datetime import UTC, datetime
from pathlib import Path
from typing import Any
from uuid import UUID

from opentelemetry import trace
from opentelemetry.trace import SpanKind
from redis.asyncio import Redis
from redis.exceptions import ConnectionError as RedisConnectionError
from redis.exceptions import RedisError, ResponseError
from redis.exceptions import TimeoutError as RedisTimeoutError
from redis.typing import EncodableT, FieldT

from knowledge_engine.config import Settings
from knowledge_engine.ingestion.metadata_sync import MetadataSyncService
from knowledge_engine.ingestion.pipeline import IngestionService
from knowledge_engine.ingestion.reembed import ReembedService
from knowledge_engine.logging import get_logger
from knowledge_engine.telemetry import extract_context

# XREADGROUP BLOCK phải ngắn hơn socket_timeout của client (deps.REDIS_SOCKET_TIMEOUT_SECONDS).
READ_BLOCK_MS = 5000

TYPE_INGEST = "ingest"
TYPE_REEMBED = "reembed"
TYPE_PURGE = "purge_embedding"
TYPE_METADATA = "document_metadata"

log = get_logger(__name__)
_tracer = trace.get_tracer(__name__)


def _entries(messages: Any) -> list[tuple[str, dict[str, str]]]:
    out: list[tuple[str, dict[str, str]]] = []
    for entry in messages or []:
        if not entry or len(entry) < 2 or not entry[1]:
            continue  # entry đã bị xoá khỏi stream (fields = None)
        out.append((str(entry[0]), {str(k): str(v) for k, v in dict(entry[1]).items()}))
    return out


def stream_entries(response: Any) -> list[tuple[str, dict[str, str]]]:
    """Normalise XREADGROUP replies: RESP2 `[[stream, [[id, fields]…]]]` or RESP3 `{stream: [[id, fields]…]}`."""
    if not response:
        return []
    streams = response.values() if isinstance(response, dict) else (item[1] for item in response)
    return [entry for messages in streams for entry in _entries(messages)]


class InvalidJobError(ValueError):
    """Message thiếu/sai field — không bao giờ xử lý được, ACK và bỏ."""


def _uuid(fields: dict[str, str], key: str) -> UUID:
    try:
        return UUID(fields[key])
    except (KeyError, ValueError) as exc:
        raise InvalidJobError(key) from exc


class IngestionConsumer:
    def __init__(
        self,
        redis: Redis,
        service: IngestionService,
        settings: Settings,
        reembed: ReembedService | None = None,
        metadata: MetadataSyncService | None = None,
    ) -> None:
        self._redis = redis
        self._service = service
        self._reembed = reembed
        self._metadata = metadata
        self._settings = settings
        self._stream = settings.ingestion_stream
        self._group = settings.ingestion_group
        self._consumer = f"{socket.gethostname()}-{os.getpid()}"
        self._semaphore = asyncio.Semaphore(settings.worker_concurrency)
        self._tasks: set[asyncio.Task[None]] = set()
        self._stopping = asyncio.Event()
        self._heartbeat = Path(settings.worker_heartbeat_file) if settings.worker_heartbeat_file else None

    async def ensure_group(self) -> None:
        try:
            await self._redis.xgroup_create(self._stream, self._group, id="0", mkstream=True)
        except ResponseError as exc:
            if "BUSYGROUP" not in str(exc):
                raise

    def stop(self) -> None:
        self._stopping.set()

    async def run(self) -> None:
        await self.ensure_group()
        log.info("worker.started", stream=self._stream, group=self._group, consumer=self._consumer)
        loop = asyncio.get_running_loop()
        next_reclaim = 0.0
        while not self._stopping.is_set():
            self._beat()
            try:
                if loop.time() >= next_reclaim:
                    await self.reclaim_stale()
                    next_reclaim = loop.time() + self._settings.worker_reclaim_interval_seconds
                response = await self._redis.xreadgroup(
                    self._group,
                    self._consumer,
                    {self._stream: ">"},
                    count=self._settings.worker_concurrency,
                    block=READ_BLOCK_MS,
                )
            # Lỗi của redis-py không kế thừa ConnectionError/OSError dựng sẵn → phải bắt riêng, nếu không worker chết.
            except (RedisConnectionError, RedisTimeoutError, ConnectionError, OSError) as exc:
                log.warning("worker.redis_unavailable", error=str(exc))
                await asyncio.sleep(3)
                continue
            for message_id, fields in stream_entries(response):
                await self._dispatch(message_id, fields)
        if self._tasks:
            await asyncio.gather(*self._tasks, return_exceptions=True)
        log.info("worker.stopped")

    def _beat(self) -> None:
        """Heartbeat cho healthcheck: vòng lặp còn quay (kể cả khi Redis tạm mất — worker vẫn đang tự thử lại)."""
        if self._heartbeat is None:
            return
        try:
            self._heartbeat.touch()
        except OSError as exc:
            log.warning("worker.heartbeat_failed", error=str(exc))

    async def _dispatch(self, message_id: str, fields: dict[str, str]) -> None:
        await self._semaphore.acquire()
        task = asyncio.create_task(self._handle(message_id, fields))
        self._tasks.add(task)
        task.add_done_callback(self._tasks.discard)

    async def reclaim_stale(self, max_pages: int = 10) -> int:
        """Take over messages left pending by a crashed worker; dead-letter poison messages. Returns #claimed."""

        cursor = "0-0"
        claimed_total = 0
        for _ in range(max_pages):
            reply: Any = await self._redis.xautoclaim(
                self._stream,
                self._group,
                self._consumer,
                min_idle_time=self._settings.worker_claim_idle_ms,
                start_id=cursor,
                count=50,
            )
            if not isinstance(reply, list | tuple) or len(reply) < 2:
                break
            cursor = str(reply[0])
            entries = _entries(reply[1])
            claimed_total += len(entries)
            for message_id, fields in entries:
                deliveries = await self._delivery_count(message_id)
                if deliveries > self._settings.worker_max_deliveries:
                    await self._dead_letter(message_id, fields, deliveries)
                else:
                    log.info("worker.reclaimed", message_id=message_id, deliveries=deliveries)
                    await self._dispatch(message_id, fields)
            if cursor in ("0-0", "0"):
                break
        return claimed_total

    async def _delivery_count(self, message_id: str) -> int:
        pending: Any = await self._redis.xpending_range(self._stream, self._group, message_id, message_id, 1)
        if pending and isinstance(pending[0], dict):
            return int(pending[0].get("times_delivered", 1))
        return 1

    async def _dead_letter(self, message_id: str, fields: dict[str, str], deliveries: int) -> None:
        raw = fields.get("documentId", "")
        job_type = fields.get("type", TYPE_INGEST)
        log.error(
            "worker.dead_letter",
            message_id=message_id,
            type=job_type,
            document_id=raw,
            knowledge_base_id=fields.get("knowledgeBaseId", ""),
            deliveries=deliveries,
        )
        if job_type == TYPE_REEMBED and self._reembed is not None:
            ids: tuple[UUID, UUID] | None
            try:
                ids = (_uuid(fields, "knowledgeBaseId"), _uuid(fields, "reembedId"))
            except InvalidJobError:
                ids = None
            if ids is not None:
                kb_id, reembed_id = ids
                reason = f"Nhúng lại thất bại sau {deliveries - 1} lần thử (worker gặp sự cố) — hãy thử lại"
                if not await self._reembed.mark_failed(kb_id, reembed_id, reason):
                    return  # platform-api chưa ghi nhận → giữ trong PEL, lần reclaim sau thử lại
        elif raw and job_type == TYPE_INGEST:
            try:
                document_id = UUID(raw)
            except ValueError:
                document_id = None
            if document_id is not None:
                reason = f"Xử lý thất bại sau {deliveries - 1} lần thử (worker gặp sự cố) — hãy thử index lại"
                if not await self._service.mark_failed(document_id, reason):
                    return  # platform-api chưa ghi nhận → giữ trong PEL, lần reclaim sau thử lại
        payload: dict[FieldT, EncodableT] = {key: value for key, value in fields.items()}
        payload.update(
            messageId=message_id,
            deliveries=str(deliveries),
            failedAt=datetime.now(UTC).isoformat(timespec="seconds"),
        )
        await self._redis.xadd(self._settings.ingestion_dead_letter_stream, payload, maxlen=10_000, approximate=True)
        await self._redis.xack(self._stream, self._group, message_id)

    def _keepalive(self, message_id: str) -> Any:
        """XCLAIM JUSTID với min-idle 0: đặt lại thời gian rảnh của message mà không tăng số lần giao."""

        async def beat() -> None:
            try:
                await self._redis.xclaim(self._stream, self._group, self._consumer, 0, [message_id], justid=True)
            except (RedisError, ConnectionError, OSError) as exc:
                log.warning("worker.heartbeat_claim_failed", message_id=message_id, error=str(exc))

        return beat

    async def _process(self, message_id: str, fields: dict[str, str], span: trace.Span) -> None:
        job_type = fields.get("type", TYPE_INGEST)
        span.set_attribute("job.type", job_type)
        if job_type == TYPE_INGEST:
            raw = fields.get("documentId")
            if not raw:
                raise InvalidJobError("documentId")
            span.set_attribute("document.id", raw)
            await self._service.process(UUID(raw))
            return
        if job_type == TYPE_METADATA:
            if self._metadata is None:
                raise RuntimeError("Worker chưa cấu hình MetadataSyncService")
            document_id = _uuid(fields, "documentId")
            span.set_attribute("document.id", str(document_id))
            await self._metadata.sync(document_id, _uuid(fields, "knowledgeBaseId"))
            return
        if job_type not in (TYPE_REEMBED, TYPE_PURGE):
            raise InvalidJobError("type")
        if self._reembed is None:
            raise RuntimeError("Worker chưa cấu hình ReembedService")
        kb_id = _uuid(fields, "knowledgeBaseId")
        span.set_attribute("knowledge_base.id", str(kb_id))
        if job_type == TYPE_REEMBED:
            await self._reembed.run(kb_id, _uuid(fields, "reembedId"), self._keepalive(message_id))
            return
        try:
            dimensions = int(fields.get("dimensions", ""))
        except ValueError as exc:
            raise InvalidJobError("dimensions") from exc
        model = fields.get("model", "")
        if not model or dimensions <= 0:
            raise InvalidJobError("model")
        await self._reembed.purge(kb_id, _uuid(fields, "workspaceId"), model, dimensions)

    async def _handle(self, message_id: str, fields: dict[str, str]) -> None:
        # CF-50: nối tiếp trace của request tải lên/lập chỉ mục lại (platform ghi `traceparent` vào job).
        with _tracer.start_as_current_span(
            "ingestion.process",
            context=extract_context(fields),
            kind=SpanKind.CONSUMER,
            attributes={"messaging.system": "redis", "messaging.message.id": message_id},
        ) as span:
            try:
                try:
                    await self._process(message_id, fields, span)
                except InvalidJobError as exc:
                    log.warning("worker.invalid_message", message_id=message_id, field=str(exc), fields=fields)
                await self._redis.xack(self._stream, self._group, message_id)
            except Exception as exc:
                # Không ACK → message ở PEL, được reclaim sau worker_claim_idle_ms (tối đa worker_max_deliveries lần).
                span.record_exception(exc)
                span.set_status(trace.StatusCode.ERROR)
                log.exception("worker.message_failed", message_id=message_id)
            finally:
                self._semaphore.release()
