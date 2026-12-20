from fastapi.testclient import TestClient

from knowledge_engine.config import Settings
from knowledge_engine.main import create_app

HEADERS = {"X-Service-Token": "test-token"}
MOCK = {"type": "MOCK"}


def client() -> TestClient:
    return TestClient(create_app(Settings(service_token="test-token")))


def test_health_is_public() -> None:
    with client() as c:
        assert c.get("/health").json() == {"status": "ok"}


def test_internal_requires_service_token() -> None:
    with client() as c:
        assert c.post("/internal/v1/providers/models", json={"provider": MOCK}).status_code == 401
        bad = {"X-Service-Token": "wrong"}
        assert c.post("/internal/v1/providers/models", json={"provider": MOCK}, headers=bad).status_code == 401


def test_list_models_and_test_connection_with_mock_provider() -> None:
    with client() as c:
        models = c.post("/internal/v1/providers/models", json={"provider": MOCK}, headers=HEADERS)
        assert models.json() == {"models": ["mock-chat", "mock-embedding"]}
        tested = c.post(
            "/internal/v1/providers/test",
            json={"provider": MOCK, "kind": "embedding", "model": "x", "dimensions": 64},
            headers=HEADERS,
        ).json()
        assert tested["ok"] is True
        assert "64" in tested["message"]
        assert "latencyMs" in tested


def test_anthropic_embedding_is_rejected_cleanly() -> None:
    with client() as c:
        body = {"provider": {"type": "ANTHROPIC", "apiKey": "k"}, "kind": "embedding", "model": "x"}
        result = c.post("/internal/v1/providers/test", json=body, headers=HEADERS).json()
        assert result["ok"] is False
        assert "embedding" in result["message"]


def test_chat_stream_validates_payload() -> None:
    with client() as c:
        assert c.post("/internal/v1/chat/stream", json={"query": ""}, headers=HEADERS).status_code == 422


def test_document_chunks_validates_paging() -> None:
    doc = "/internal/v1/documents/7b0c1a52-0d3e-4b8e-9a41-2c7d9e0b5f13/chunks"
    with client() as c:
        assert c.get(doc, params={"limit": 500}, headers=HEADERS).status_code == 422
        assert c.get(doc, params={"offset": -1}, headers=HEADERS).status_code == 422


def test_titles_with_mock_provider() -> None:
    body = {"llm": {"provider": MOCK, "model": "mock"}, "question": "Nghỉ phép mấy ngày?", "answer": "12 ngày"}
    with client() as c:
        response = c.post("/internal/v1/titles", json=body, headers=HEADERS)
    assert response.status_code == 200
    assert set(response.json()) == {"title"}
