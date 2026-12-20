"""CF-18: sinh tiêu đề ngắn cho hội thoại. Lỗi/kết quả rác → None, platform giữ tiêu đề cắt từ câu hỏi."""

import re

from knowledge_engine.providers.base import ChatMessage, ChatModel, ChatParams, ProviderError, complete
from knowledge_engine.schemas import TitleRequest

MAX_TITLE_CHARS = 80
_QUESTION_CHARS = 1500
_ANSWER_CHARS = 1500

TITLE_SYSTEM = (
    "Bạn đặt tiêu đề cho cuộc hội thoại. Viết MỘT tiêu đề ngắn (tối đa 8 từ), cùng ngôn ngữ với câu hỏi, "
    "nêu đúng chủ đề người dùng hỏi. Chỉ trả về tiêu đề: không ngoặc kép, không dấu chấm cuối, không giải thích."
)

_PREFIX = re.compile(r"^(tiêu đề|title)\s*[:：-]\s*", re.IGNORECASE)
_QUOTES = "\"'“”‘’«»`*#"


def clean_title(raw: str) -> str | None:
    """Lấy dòng có nội dung đầu tiên, bỏ tiền tố/ngoặc/dấu câu cuối, giới hạn độ dài."""
    line = next((s.strip() for s in raw.splitlines() if s.strip()), "")
    line = _PREFIX.sub("", line).strip().strip(_QUOTES).strip().rstrip(".。!:;,").strip()
    line = re.sub(r"\s+", " ", line)
    if not line:
        return None
    if len(line) > MAX_TITLE_CHARS:
        line = line[: MAX_TITLE_CHARS - 1].rstrip() + "…"
    return line


async def generate_title(chat: ChatModel, request: TitleRequest) -> str | None:
    content = f"Câu hỏi:\n{request.question[:_QUESTION_CHARS]}"
    if request.answer.strip():
        content += f"\n\nCâu trả lời:\n{request.answer[:_ANSWER_CHARS]}"
    params = ChatParams(
        model=request.llm.model,
        temperature=0.2 if request.llm.temperature is not None else None,
        max_tokens=1024,  # đủ cho model suy luận; tiêu đề thật chỉ vài chục token
        reasoning_effort=request.llm.reasoning_effort,
    )
    try:
        result = await complete(chat, TITLE_SYSTEM, [ChatMessage("user", content)], params)
    except ProviderError:
        return None
    return clean_title(result.text)
