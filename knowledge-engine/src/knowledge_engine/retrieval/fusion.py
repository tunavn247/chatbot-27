from collections.abc import Hashable, Sequence


def reciprocal_rank_fusion[K: Hashable](rankings: Sequence[Sequence[K]], k: int = 60) -> list[tuple[K, float]]:
    """Reciprocal Rank Fusion: score(d) = Σ 1 / (k + rank_i(d)), rank starting at 1.

    Note: RRF scores are rank-based (max ≈ n_lists / (k+1)) — never compare them to cosine thresholds.
    """

    scores: dict[K, float] = {}
    for ranking in rankings:
        for rank, key in enumerate(ranking, start=1):
            scores[key] = scores.get(key, 0.0) + 1.0 / (k + rank)
    return sorted(scores.items(), key=lambda item: item[1], reverse=True)
