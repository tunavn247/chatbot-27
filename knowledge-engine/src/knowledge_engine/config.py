from functools import lru_cache

from pydantic import Field
from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    """Runtime configuration, loaded from environment variables (and `.env` in dev)."""

    model_config = SettingsConfigDict(env_file=".env", env_file_encoding="utf-8", extra="ignore")

    app_name: str = "knowledge-engine"
    log_level: str = "INFO"
    log_json: bool = False

    database_url: str = "postgresql+asyncpg://knowledge:knowledge-dev@localhost:5432/knowledge"
    qdrant_url: str = "http://localhost:6333"
    qdrant_api_key: str | None = None
    redis_url: str = "redis://localhost:6379/0"

    platform_base_url: str = "http://localhost:8080"
    service_token: str = Field(default="dev-service-token-change-me", repr=False)

    # Provider calls
    provider_timeout_seconds: float = 120.0
    provider_max_retries: int = 2
    # CF-13: trợ lý có provider dự phòng → provider chính phải bắt đầu phản hồi trong ngần này giây (0 = không giới hạn)
    chat_backup_first_chunk_timeout_seconds: float = 20.0
    embedding_batch_size: int = 64

    # Retrieval
    context_token_budget: int = 6000
    rrf_k: int = 60

    # Ingestion worker
    ingestion_stream: str = "ingestion:jobs"
    ingestion_group: str = "knowledge-engine"
    worker_concurrency: int = 2
    worker_claim_idle_ms: int = 600_000
    worker_reclaim_interval_seconds: float = 60.0
    worker_max_deliveries: int = 3  # quá số lần giao này → dead-letter + FAILED (ADR-0006)
    # Worker chạm tệp này mỗi vòng đọc (≤ READ_BLOCK_MS); healthcheck compose kiểm tra độ mới. Rỗng = tắt.
    worker_heartbeat_file: str = ""
    ingestion_dead_letter_stream: str = "ingestion:dead"
    max_document_bytes: int = 50 * 1024 * 1024
    # CF-23: job nhúng lại/dọn point của cùng một kho chạy tuần tự (advisory lock Postgres). Chờ khoá tối đa ngần này
    # giây rồi bỏ cuộc (message không ACK → được reclaim và thử lại sau worker_claim_idle_ms).
    reembed_lock_wait_seconds: float = Field(default=120.0, ge=0)

    # CF-41: quét prompt injection lúc ingest (ingestion/injection.py). Điểm = tổng trọng số luật khớp.
    # ≥ block → chunk `blocked` (không embed/index, không vào ngữ cảnh); ≥ flag → chỉ đánh dấu `injection_risk`.
    injection_scan_enabled: bool = True
    injection_flag_threshold: int = Field(default=3, ge=1)
    injection_block_threshold: int = Field(default=6, ge=1)


@lru_cache(maxsize=1)
def get_settings() -> Settings:
    return Settings()
