import re
import unicodedata

_SMALLTALK_PHRASES = frozenset(
    {
        "xin chào", "chào", "chào bạn", "chào em", "chào anh", "chào chị", "alo", "hello", "hi", "hey",
        "cảm ơn", "cám ơn", "cảm ơn bạn", "cảm ơn nhiều", "thanks", "thank you", "ok", "oke", "okay",
        "tạm biệt", "bye", "good morning", "good evening", "chào buổi sáng", "chào buổi tối",
    }
)  # fmt: skip
_SMALLTALK_HEADS = frozenset({"chào", "hello", "hi", "hey", "cảm", "cám", "thanks", "thank"})
_PUNCT_RE = re.compile(r"[^\w\s]", re.UNICODE)


def normalise(text: str) -> str:
    text = unicodedata.normalize("NFC", text).lower()
    return " ".join(_PUNCT_RE.sub(" ", text).split())


def is_smalltalk(query: str) -> bool:
    """Greetings/thanks short-circuit retrieval (nothing is said about documents, so this is not naive RAG)."""

    norm = normalise(query)
    if norm in _SMALLTALK_PHRASES:
        return True
    tokens = norm.split()
    return 0 < len(tokens) <= 4 and tokens[0] in _SMALLTALK_HEADS and "?" not in query
