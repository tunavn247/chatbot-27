"""Sparse (lexical) vectors for hybrid retrieval.

TF is computed here; IDF is applied by Qdrant (`modifier=idf` on the sparse vector). Tokens are hashed to
stable 32-bit indices with BLAKE2b so ingestion and query time always agree, with no vocabulary to store.
Unigrams + bigrams: Vietnamese compound words ("thời gian", "hợp đồng") become single features.
"""

import hashlib
import itertools
import math
import re
import unicodedata
from collections import Counter

_TOKEN_RE = re.compile(r"\w+", re.UNICODE)
_MAX_TOKEN_LEN = 40


def tokenize(text: str) -> list[str]:
    normalised = unicodedata.normalize("NFC", text).lower()
    return [t for t in _TOKEN_RE.findall(normalised) if len(t) <= _MAX_TOKEN_LEN and t != "_"]


def features(text: str) -> list[str]:
    tokens = tokenize(text)
    bigrams = [f"{a}_{b}" for a, b in itertools.pairwise(tokens)]
    return tokens + bigrams


def feature_index(feature: str) -> int:
    return int.from_bytes(hashlib.blake2b(feature.encode("utf-8"), digest_size=4).digest(), "big")


def sparse_vector(text: str) -> tuple[list[int], list[float]]:
    """Return (indices, values) with sub-linear TF weighting (1 + ln tf); hash collisions are summed."""

    counts = Counter(features(text))
    weights: dict[int, float] = {}
    for feature, tf in counts.items():
        idx = feature_index(feature)
        weights[idx] = weights.get(idx, 0.0) + 1.0 + math.log(tf)
    indices = sorted(weights)
    return indices, [weights[i] for i in indices]
