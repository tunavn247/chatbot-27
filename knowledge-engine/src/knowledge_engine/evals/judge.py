"""LLM-as-judge for correctness and faithfulness. Use a different model than the one under test."""

import json
import re
from dataclasses import dataclass

from knowledge_engine.evals.golden import GoldenCase
from knowledge_engine.evals.metrics import CaseRun
from knowledge_engine.providers.base import ChatMessage, ChatModel, ChatParams, ProviderError, complete

JUDGE_SYSTEM = """Bạn là giám khảo chấm câu trả lời của một chatbot hỏi đáp tài liệu nội bộ.
Bạn nhận: câu hỏi, đáp án chuẩn, câu trả lời của chatbot và các nguồn chatbot đã trích dẫn.

Chấm hai tiêu chí:
1. correctness — câu trả lời có khớp đáp án chuẩn về nội dung (con số, điều kiện, chủ thể) không:
   1 = đúng và đủ ý chính; 0.5 = đúng một phần hoặc thiếu ý quan trọng; 0 = sai, trả lời né, hoặc mâu thuẫn.
   Không trừ điểm vì cách diễn đạt, độ dài hay thông tin bổ sung ĐÚNG.
2. faithfulness — tỷ lệ (0 đến 1) các khẳng định trong câu trả lời được các nguồn đã trích dẫn hỗ trợ.
   Câu trả lời không trích dẫn nguồn nào nhưng có khẳng định sự kiện → 0.

Chỉ trả về MỘT đối tượng JSON, không thêm chữ nào khác:
{"correctness": 0 | 0.5 | 1, "faithfulness": <số 0..1>, "reason": "<một câu ngắn bằng tiếng Việt>"}"""

_JSON_RE = re.compile(r"\{.*\}", re.DOTALL)
_MAX_SOURCE_CHARS = 2500


@dataclass(slots=True, frozen=True)
class Verdict:
    correctness: float
    faithfulness: float | None
    reason: str


def build_judge_message(case: GoldenCase, run: CaseRun) -> str:
    by_index = {p.index: p for p in run.passages}
    cited = [by_index[c] for c in run.citations if c in by_index]
    sources = "\n\n".join(f"[{p.index}] ({p.document_name})\n{p.content[:_MAX_SOURCE_CHARS]}" for p in cited)
    return (
        f"<question>\n{case.question}\n</question>\n"
        f"<expected_answer>\n{case.expected_answer or ''}\n</expected_answer>\n"
        f"<answer>\n{run.answer}\n</answer>\n"
        f"<cited_sources>\n{sources or '(không trích dẫn nguồn nào)'}\n</cited_sources>"
    )


def _snap(value: float) -> float:
    return min((0.0, 0.5, 1.0), key=lambda option: abs(option - value))


def parse_verdict(text: str) -> Verdict | None:
    """Tolerant parse: first {...} block; correctness snapped to 0/0.5/1, faithfulness clamped to [0, 1]."""

    match = _JSON_RE.search(text)
    if not match:
        return None
    try:
        data = json.loads(match.group(0))
        correctness = float(data["correctness"])
        faithfulness = float(data.get("faithfulness", 0.0))
    except ValueError, TypeError, KeyError:
        return None
    if not (correctness == correctness and faithfulness == faithfulness):  # NaN
        return None
    reason = str(data.get("reason", "")).strip()[:500]
    return Verdict(_snap(correctness), min(1.0, max(0.0, faithfulness)), reason)


class Judge:
    def __init__(self, llm: ChatModel, model: str, *, send_temperature: bool = True) -> None:
        self._llm = llm
        # Claude: không gửi temperature (CLAUDE.md); các provider khác: 0 cho ổn định.
        self._params = ChatParams(model=model, temperature=0.0 if send_temperature else None, max_tokens=1024)

    async def evaluate(self, case: GoldenCase, run: CaseRun) -> Verdict | None:
        """None when the case is not judged (no expected answer, no answer) or the judge output is unusable."""

        if not case.expected_answer or run.status == "ERROR":
            return None
        if run.status == "FALLBACK":
            # Câu có đáp án mà bot từ chối → sai; không cần gọi judge.
            return Verdict(0.0, None, "Chatbot trả lời dự phòng dù tài liệu có thông tin")
        message = ChatMessage("user", build_judge_message(case, run))
        try:
            result = await complete(self._llm, JUDGE_SYSTEM, [message], self._params)
        except ProviderError:
            return None
        return parse_verdict(result.text)
