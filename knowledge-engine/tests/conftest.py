import os

# Test không bao giờ chạm hạ tầng thật / secret thật.
os.environ.setdefault("SERVICE_TOKEN", "test-token")
os.environ.setdefault("DATABASE_URL", "postgresql+asyncpg://test:test@127.0.0.1:1/test")
os.environ.setdefault("QDRANT_URL", "http://127.0.0.1:1")
os.environ.setdefault("REDIS_URL", "redis://127.0.0.1:1/0")
