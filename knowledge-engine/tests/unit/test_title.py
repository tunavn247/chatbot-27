from collections.abc import AsyncIterator

import pytest

from knowledge_engine.chat.title import MAX_TITLE_CHARS, clean_title, generate_title
from knowledge_engine.providers.base import ChatChunk, ChatMessage, ChatParams, ProviderError
from knowledge_engine.schemas import LlmSpec, ProviderSpec, ProviderType, TitleRequest


class FakeChat:
    def __init__(self, reply: str | Exception) -> None:
        self.reply = reply
        self.seen: list[tuple[str, list[ChatMessage], ChatParams]] = []

    async def stream(self, system: str, messages: list[ChatMessage], params: ChatParams) -> AsyncIterator[ChatChunk]:
        self.seen.append((system, messages, params))
        if isinstance(self.reply, Exception):
            raise self.reply
        yield ChatChunk(delta=self.reply)

    async def list_models(self) -> list[str]:
        return []


def _request(answer: str = "Được nghỉ 12 ngày.", temperature: float | None = 0.7) -> TitleRequest:
    return TitleRequest(
        llm=LlmSpec(provider=ProviderSpec(type=ProviderType.MOCK), model="m", temperature=temperature),
        question="Nhân viên chính thức được nghỉ phép bao nhiêu ngày mỗi năm?",
        answer=answer,
    )


@pytest.mark.parametrize(
    ("raw", "expected"),
    [
        ('"Số ngày nghỉ phép năm."', "Số ngày nghỉ phép năm"),
        ("Tiêu đề: Chính sách   làm thêm giờ\nGiải thích thêm…", "Chính sách làm thêm giờ"),
        ("\n\n**Quy trình hoàn ứng**\n", "Quy trình hoàn ứng"),
        ("Title - Leave policy", "Leave policy"),
        ('  ""  ', None),
        ("", None),
    ],
)
def test_clean_title(raw: str, expected: str | None) -> None:
    assert clean_title(raw) == expected


def test_clean_title_truncates() -> None:
    title = clean_title("a" * 200)
    assert title is not None
    assert len(title) == MAX_TITLE_CHARS
    assert title.endswith("…")


async def test_generate_title_sends_question_and_answer() -> None:
    chat = FakeChat("Ngày nghỉ phép năm")
    assert await generate_title(chat, _request()) == "Ngày nghỉ phép năm"
    _, messages, params = chat.seen[0]
    assert "nghỉ phép bao nhiêu ngày" in messages[0].content
    assert "Câu trả lời" in messages[0].content
    assert params.model == "m"
    assert params.temperature == 0.2


async def test_generate_title_without_answer_or_temperature() -> None:
    chat = FakeChat("Nghỉ phép")
    await generate_title(chat, _request(answer="  ", temperature=None))
    _, messages, params = chat.seen[0]
    assert "Câu trả lời" not in messages[0].content
    assert params.temperature is None


async def test_generate_title_provider_error_returns_none() -> None:
    assert await generate_title(FakeChat(ProviderError("rate_limited", "x")), _request()) is None
