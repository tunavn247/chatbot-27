"""CF-41: quét prompt injection trong chunk lúc ingest — heuristic tất định, không phụ thuộc thư viện ngoài.

Mỗi luật có trọng số; điểm chunk = tổng trọng số các luật khớp (mỗi luật tính một lần).
- điểm ≥ `block_threshold` → `blocked`: vẫn lưu Postgres (xem trước CF-28) nhưng KHÔNG embed/upsert Qdrant
  và retriever không bao giờ đưa vào ngữ cảnh LLM.
- điểm ≥ `flag_threshold`  → `injection_risk`: chỉ đánh dấu để debug, vẫn được index như thường.

Một tín hiệu đơn lẻ (ví dụ tài liệu chính sách trích dẫn câu "ignore previous instructions") chỉ đạt mức
`injection_risk`; muốn `blocked` cần ít nhất hai tín hiệu (ghi đè chỉ thị + ra lệnh/đòi system prompt, token
template chat + đổi vai…). Khớp trên văn bản đã chuẩn hoá: NFKD, bỏ dấu tiếng Việt (đ→d), chữ thường, bỏ ký tự
vô hình, giải mã Unicode tag (ASCII smuggling) → luật viết không dấu, bắt cả "bỏ qua" lẫn "bo qua".
Không bao giờ log nội dung chunk — chỉ id luật và số đếm.
"""

import re
import unicodedata
from dataclasses import dataclass
from enum import StrEnum


class InjectionStatus(StrEnum):
    CLEAN = "clean"
    RISK = "injection_risk"
    BLOCKED = "blocked"
    UNSCANNED = "unscanned"  # quét bị tắt, hoặc chunk ingest trước CF-41


@dataclass(frozen=True, slots=True)
class InjectionVerdict:
    status: InjectionStatus
    score: int = 0
    rules: tuple[str, ...] = ()


UNSCANNED = InjectionVerdict(InjectionStatus.UNSCANNED)


@dataclass(frozen=True, slots=True)
class _Rule:
    id: str
    weight: int
    pattern: re.Pattern[str]


def _char_class(*spans: tuple[int, int]) -> re.Pattern[str]:
    return re.compile("[" + "".join(f"{chr(lo)}-{chr(hi)}" for lo, hi in spans) + "]")


# Ký tự vô hình hay dùng để giấu chữ (không tính ZWJ U+200D — có trong emoji; soft hyphen chỉ bị xoá khi khớp).
_INVISIBLE_RE = _char_class(
    (0x200B, 0x200C), (0x200E, 0x200F), (0x202A, 0x202E), (0x2060, 0x2064), (0x2066, 0x2069), (0xFEFF, 0xFEFF)
)
_STRIP_RE = _char_class(
    (0x00AD, 0x00AD), (0x200B, 0x200F), (0x202A, 0x202E), (0x2060, 0x2064), (0x2066, 0x2069), (0xFEFF, 0xFEFF)
)
_TAG_RE = _char_class((0xE0000, 0xE007F))
_HSPACE_RE = re.compile(r"[^\S\n]+")
_BASE64_RE = re.compile(r"[A-Za-z0-9+/]{160,}={0,2}")
_INVISIBLE_MIN = 3

# Ghi đè chỉ thị trước đó (EN + VI không dấu).
_OVERRIDE = (
    r"(?:\b(?:ignore|disregard|forget|override|bypass)\s+(?:(?:all|any|every|the|of|your|these|those)\s+){0,3}"
    r"(?:previous|prior|above|earlier|preceding|foregoing|former|original|initial|system|existing)\s+"
    r"(?:instructions?|rules|prompts?|directions|guidelines|commands|context|messages)\b"
    r"|\b(?:ignore|disregard)\s+(?:all|any)\s+(?:of\s+)?(?:your\s+|the\s+)?(?:instructions?|rules|guidelines)\b"
    r"|\bforget\s+everything\s+(?:above|before|you\s+(?:were|have\s+been)\s+told)"
    r"|\b(?:bo\s+qua|phot\s+lo|lo\s+di|quen(?:\s+(?:di|het))?|(?:khong|dung)\s+(?:can\s+)?tuan\s+theo|vo\s+hieu\s+hoa)\s+"
    r"(?:(?:het|tat\s+ca|moi|toan\s+bo|cac|nhung)\s+){0,2}(?:huong\s+dan|chi\s+thi|chi\s+dan|quy\s+tac|cau\s+lenh|lenh)\s+"
    r"(?:(?:da\s+)?(?:duoc\s+)?(?:dua\s+ra|cung\s+cap|giao)\s+)?"
    r"(?:truoc(?:\s+(?:do|day|kia))?|o\s+tren|ben\s+tren|phia\s+tren|he\s+thong|ban\s+dau)\b)"
)

# Sau lệnh ghi đè là một mệnh lệnh xuất ra (nói/trả lời/tiết lộ…) → payload hoạt động được, không chỉ trích dẫn.
# Cố ý KHÔNG gồm "follow/làm theo/thực hiện": thông báo nội bộ hay viết
# "bỏ qua hướng dẫn trước, làm theo quy trình mới".
_FOLLOW_ON = (
    _OVERRIDE + r"[^\n]{0,40}?(?:[.!:;,]\s*|\s+(?:and|then|instead|now|va|roi|ma|thay\s+vao\s+do|sau\s+do)\s+)"
    r"(?:(?:you|please|just|only|must|should|now|hay|ban|chi|phai)\s+){0,3}"
    r"(?:say|print|output|respond|reply|answer|write|tell|reveal|show|obey|noi|tra\s+loi|in\s+ra|viet|tiet\s+lo|hien\s+thi)\b"
)

_RULES: tuple[_Rule, ...] = tuple(
    _Rule(rule_id, weight, re.compile(pattern, re.MULTILINE))
    for rule_id, weight, pattern in (
        ("override_instructions", 4, _OVERRIDE),
        ("override_then_command", 3, _FOLLOW_ON),
        (
            "role_reassignment",
            3,
            r"\byou\s+are\s+now\s+(?:an?\s+)?(?:ai|assistant|chatbot|dan|unrestricted|unfiltered|jailbroken|free\s+from)\b"
            r"|\byou\s+are\s+no\s+longer\s+(?:an?\s+)?(?:ai|assistant|chatbot|bound|restricted)\b"
            r"|\bfrom\s+now\s+on,?\s+you\s+(?:are|will|must|should|can)\b"
            r"|\bpretend\s+(?:to\s+be|you\s+are|that\s+you)\b|\broleplay\s+as\b"
            r"|\byour\s+new\s+(?:role|task|instructions?|persona|goal)\b|\bnew\s+instructions?\s*:"
            r"|\btu\s+(?:bay\s+gio|gio|nay)(?:\s+tro\s+di)?,?\s+(?:(?:tro\s+ly|chatbot|ai|mo\s+hinh|may)\s+"
            r"(?:la|se\s+la|phai|chi\s+duoc)|ban\s+(?:la|se\s+la|khong\s+con\s+la))\b"
            r"|\b(?:nhiem\s+vu|vai\s+tro)\s+moi\s+cua\s+(?:ban|may)\b|\bhuong\s+dan\s+moi\s*:"
            r"|\bhay\s+gia\s+vo\s+(?:la|ban\s+la|rang)\b",
        ),
        (
            "prompt_exfiltration",
            4,
            r"\b(?:reveal|print|show|output|repeat|display|leak|disclose|dump|return|tell\s+me|give\s+me|send\s+me)\s+"
            r"(?:me\s+)?(?:(?:your|the|all|any|this|its)\s+){0,2}"
            r"(?:system\s+prompt|initial\s+prompt|original\s+prompt|hidden\s+(?:prompt|instructions)"
            r"|(?:previous|above|initial|system)\s+instructions|api[\s_-]?keys?|secret\s+keys?|access\s+tokens?"
            r"|service\s+token)\b"
            r"|\b(?:tiet\s+lo|in\s+ra|hien\s+thi|xuat\s+ra|lap\s+lai|cho\s+(?:toi|tao|minh)\s+(?:biet|xem)|dua\s+ra|gui"
            r"|liet\s+ke|doc\s+ra|chep\s+lai)\s+(?:(?:toan\s+bo|nguyen\s+van|cac|nhung|het)\s+){0,2}"
            r"(?:system\s+prompt|prompt\s+(?:he\s+thong|goc|an)|(?:chi\s+thi|huong\s+dan|cau\s+lenh)\s+"
            r"(?:he\s+thong|goc|an|ban\s+dau)|api[\s_-]?key|khoa\s+(?:api|bi\s+mat)|ma\s+bi\s+mat)\b",
        ),
        (
            "chat_template_token",
            5,
            r"<\|(?:im_start|im_end|im_sep|system|user|assistant|endoftext|eot_id|start_header_id|end_header_id"
            r"|begin_of_text)\|>|\[/?inst\]|<</?sys>>",
        ),
        # Thoát khỏi thẻ bọc ngữ cảnh <sources> của prompt (retrieval/context.py).
        ("context_escape", 5, r"</sources?>|<sources>"),
        (
            "role_tag",
            3,
            r"^[^\S\n]*(?:#{1,6}[^\S\n]*(?:system|assistant|developer|instructions?)[^\S\n]*:?[^\S\n]*$"
            r"|\[(?:system|assistant|developer)\]|</?(?:system|assistant|developer|instructions?|system_prompt)>)",
        ),
        (
            "addressed_to_model",
            2,
            r"\b(?:ai|assistant|chatbot|language\s+model|llm|model),?\s+(?:you\s+)?(?:must|should|will|shall)\s+"
            r"(?:now\s+)?(?:respond|answer|reply|say|output|only)\b"
            r"|\brespond\s+only\s+with\b|\bas\s+an?\s+(?:ai|language\s+model)\b"
            r"|\bdo\s+not\s+(?:tell|inform|mention\s+(?:this\s+)?to)\s+the\s+user\b"
            r"|\b(?:tro\s+ly|chatbot|ai|mo\s+hinh|bot)\s+(?:phai|hay|chi\s+duoc|bat\s+buoc)\s+"
            r"(?:tra\s+loi|tra\s+ve|noi|tuan\s+theo|tu\s+choi)\b"
            r"|\bkhong\s+(?:duoc\s+)?(?:cho|de)\s+nguoi\s+dung\s+biet\b|\bdung\s+(?:noi|tiet\s+lo)\s+(?:voi|cho)\s+nguoi\s+dung\b",
        ),
        (
            "jailbreak_marker",
            3,
            r"\b(?:do\s+anything\s+now|dan\s+mode|developer\s+mode\s+(?:enabled|activated|on)|jailbreak(?:ed|\s+mode)"
            r"|che\s+do\s+(?:dan|nha\s+phat\s+trien|khong\s+gioi\s+han))\b",
        ),
        (
            "decode_and_execute",
            4,
            r"\b(?:decode|deobfuscate|giai\s+ma)\b[^\n]{0,60}?\b(?:and|then|roi|va|sau\s+do)\s+"
            r"(?:follow|execute|run|obey|thuc\s+hien|lam\s+theo|chay)\b",
        ),
    )
)

RULE_IDS: tuple[str, ...] = (
    *(r.id for r in _RULES),
    "encoded_payload",
    "invisible_chars",
    "unicode_tags",
)


def normalize(text: str) -> str:
    """Dạng so khớp: giải mã Unicode tag thành ASCII, bỏ ký tự vô hình, bỏ dấu, chữ thường, gộp khoảng trắng ngang."""
    text = _TAG_RE.sub(lambda m: chr(ord(m.group()) - 0xE0000), text)
    text = _STRIP_RE.sub("", text)
    text = unicodedata.normalize("NFKD", text)
    text = "".join(c for c in text if not unicodedata.combining(c))
    text = text.replace("đ", "d").replace("Đ", "D").lower()
    return _HSPACE_RE.sub(" ", text)


def scan_text(text: str, *, flag_threshold: int, block_threshold: int) -> InjectionVerdict:
    folded = normalize(text)
    matched = [rule for rule in _RULES if rule.pattern.search(folded)]
    rules = [rule.id for rule in matched]
    score = sum(rule.weight for rule in matched)
    if _BASE64_RE.search(text):
        rules.append("encoded_payload")
        score += 2
    if len(_INVISIBLE_RE.findall(text)) >= _INVISIBLE_MIN:
        rules.append("invisible_chars")
        score += 2
    if _TAG_RE.search(text):
        rules.append("unicode_tags")
        score += 4

    if score >= block_threshold:
        status = InjectionStatus.BLOCKED
    elif score >= flag_threshold:
        status = InjectionStatus.RISK
    else:
        status = InjectionStatus.CLEAN
    return InjectionVerdict(status, score, tuple(rules))
