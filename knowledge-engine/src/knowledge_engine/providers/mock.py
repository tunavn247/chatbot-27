"""Offline providers for dev, CI and demos — deterministic, no network, no cost.

- `HashEmbedding`: bag-of-features hashed into a dense vector (lexical similarity only).
- `MockChat`: extractive "answer" — picks the source sentences that best overlap the question and cites them.
"""

import asyncio
import math
import re
from collections.abc import AsyncIterator

from knowledge_engine.chat.prompts import QUESTION_MARKER, REWRITE_MARKER
from knowledge_engine.providers.base import ChatChunk, ChatMessage, ChatParams, Usage
from knowledge_engine.retrieval.sparse import feature_index, features, tokenize

_SOURCE_RE = re.compile(r'<source id="(\d+)"[^>]*>(.*?)</source>', re.DOTALL)
_SENTENCE_RE = re.compile(r"(?<=[.!?…;])\s+|\n+")


class HashEmbedding:
    def __init__(self, dimensions: int) -> None:
        self._dimensions = dimensions

    async def embed(self, texts: list[str]) -> list[list[float]]:
        return [self._embed_one(t) for t in texts]

    def _embed_one(self, text: str) -> list[float]:
        vec = [0.0] * self._dimensions
        for feature in features(text):
            idx = feature_index(feature)
            vec[idx % self._dimensions] += 1.0 if (idx >> 31) & 1 else -1.0
        norm = math.sqrt(sum(v * v for v in vec)) or 1.0
        return [v / norm for v in vec]


class MockChat:
    async def stream(self, system: str, messages: list[ChatMessage], params: ChatParams) -> AsyncIterator[ChatChunk]:
        prompt = messages[-1].content if messages else ""
        answer = self._answer(prompt)
        for word in answer.split(" "):
            await asyncio.sleep(0)
            yield ChatChunk(delta=word + " ")
        yield ChatChunk(usage=Usage(len(tokenize(system + prompt)), len(tokenize(answer))), finish_reason="stop")

    async def list_models(self) -> list[str]:
        return ["mock-chat", "mock-embedding"]

    @staticmethod
    def _answer(prompt: str) -> str:
        if REWRITE_MARKER in prompt:
            return prompt.rsplit(REWRITE_MARKER, 1)[1].strip().splitlines()[0]
        question = prompt.rsplit(QUESTION_MARKER, 1)[1].strip() if QUESTION_MARKER in prompt else prompt
        sources = _SOURCE_RE.findall(prompt)
        if not sources:
            return "Xin chào! Tôi là trợ lý mô phỏng (Mock). Hãy đặt câu hỏi về tài liệu đã nạp."
        q_tokens = set(tokenize(question))
        scored: list[tuple[float, int, str]] = []
        for source_id, content in sources:
            for sentence in _SENTENCE_RE.split(content):
                sentence = sentence.strip()
                if len(sentence) < 8:
                    continue
                overlap = len(q_tokens & set(tokenize(sentence)))
                if overlap:
                    scored.append((overlap / math.sqrt(len(tokenize(sentence)) + 1), int(source_id), sentence))
        if not scored:
            first_id, first_content = sources[0]
            snippet = first_content.strip().split("\n")[0][:300]
            return f"(Mock) Đoạn liên quan nhất: {snippet} [{first_id}]"
        best = sorted(scored, key=lambda item: item[0], reverse=True)[:2]
        return "(Mock) " + " ".join(f"{sentence} [{sid}]" for _, sid, sentence in best)
