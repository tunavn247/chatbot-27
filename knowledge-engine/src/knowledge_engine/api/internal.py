"""Internal API consumed by platform-api only (X-Service-Token, internal network)."""

import time
from uuid import UUID

from fastapi import APIRouter, Depends, Query, Request, Response, status
from fastapi.responses import StreamingResponse

from knowledge_engine.chat.pipeline import run_chat
from knowledge_engine.chat.sse import to_sse
from knowledge_engine.chat.title import generate_title
from knowledge_engine.config import get_settings
from knowledge_engine.deps import Deps
from knowledge_engine.providers.base import ChatMessage, ChatParams, ProviderError, complete
from knowledge_engine.schemas import (
    ChatRequest,
    ChunkPage,
    ProviderModelsRequest,
    ProviderModelsResponse,
    ProviderTestRequest,
    ProviderTestResponse,
    TitleRequest,
    TitleResponse,
)
from knowledge_engine.security import require_service_token

router = APIRouter(prefix="/internal/v1", dependencies=[Depends(require_service_token)], tags=["internal"])


def _deps(request: Request) -> Deps:
    deps: Deps = request.app.state.deps
    return deps


@router.post("/chat/stream", response_class=StreamingResponse)
async def chat_stream(body: ChatRequest, request: Request) -> StreamingResponse:
    deps = _deps(request)
    events = run_chat(
        body,
        deps.retriever,
        deps.providers.chat,
        backup_first_chunk_timeout=get_settings().chat_backup_first_chunk_timeout_seconds,
    )
    return StreamingResponse(
        to_sse(events),
        media_type="text/event-stream",
        headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"},
    )


@router.post("/providers/test", response_model=ProviderTestResponse)
async def test_provider(body: ProviderTestRequest, request: Request) -> ProviderTestResponse:
    deps = _deps(request)
    started = time.perf_counter()
    try:
        if body.kind == "embedding":
            embedder = deps.providers.embedding_probe(body.provider, body.model, body.dimensions)
            vectors = await embedder.embed(["kiểm tra kết nối"])
            message = f"OK — vector {len(vectors[0])} chiều"
        else:
            chat = deps.providers.chat(body.provider)
            result = await complete(
                chat,
                "Trả lời đúng một từ: OK",
                [ChatMessage("user", "ping")],
                ChatParams(model=body.model, max_tokens=1024),
            )
            message = f"OK — {result.text.strip()[:80] or '(rỗng)'}"
        return ProviderTestResponse(ok=True, latency_ms=int((time.perf_counter() - started) * 1000), message=message)
    except ProviderError as exc:
        return ProviderTestResponse(
            ok=False, latency_ms=int((time.perf_counter() - started) * 1000), message=f"{exc.code}: {exc.message}"
        )


@router.post("/providers/models", response_model=ProviderModelsResponse)
async def list_models(body: ProviderModelsRequest, request: Request) -> ProviderModelsResponse:
    deps = _deps(request)
    try:
        models = await deps.providers.chat(body.provider).list_models()
    except ProviderError:
        models = []
    return ProviderModelsResponse(models=models)


@router.post("/titles", response_model=TitleResponse)
async def conversation_title(body: TitleRequest, request: Request) -> TitleResponse:
    return TitleResponse(title=await generate_title(_deps(request).providers.chat(body.llm.provider), body))


@router.get("/documents/{document_id}/chunks", response_model=ChunkPage)
async def document_chunks(
    document_id: UUID,
    request: Request,
    offset: int = Query(default=0, ge=0),
    limit: int = Query(default=50, ge=1, le=200),
) -> ChunkPage:
    return await _deps(request).ingestion.list_chunks(document_id, offset, limit)


@router.delete("/documents/{document_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_document(document_id: UUID, request: Request) -> Response:
    await _deps(request).ingestion.delete_document(document_id)
    return Response(status_code=status.HTTP_204_NO_CONTENT)
