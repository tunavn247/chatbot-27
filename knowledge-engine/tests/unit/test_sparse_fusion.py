from knowledge_engine.retrieval.fusion import reciprocal_rank_fusion
from knowledge_engine.retrieval.sparse import feature_index, features, sparse_vector, tokenize


def test_tokenize_keeps_vietnamese_diacritics_and_numbers() -> None:
    assert tokenize("Điều 11: Thời gian THỬ việc") == ["điều", "11", "thời", "gian", "thử", "việc"]


def test_features_include_bigrams_for_compound_words() -> None:
    assert "thời_gian" in features("thời gian thử việc")


def test_feature_index_is_stable_32bit() -> None:
    assert feature_index("hợp_đồng") == feature_index("hợp_đồng")
    assert 0 <= feature_index("x") < 2**32


def test_sparse_vector_sorted_unique_and_sublinear_tf() -> None:
    indices, values = sparse_vector("lương lương lương thưởng")
    assert indices == sorted(set(indices))
    weights = dict(zip(indices, values, strict=True))
    assert weights[feature_index("lương")] > weights[feature_index("thưởng")]
    assert weights[feature_index("lương")] < 3  # 1 + ln 3


def test_rrf_rewards_agreement_between_rankings() -> None:
    fused = reciprocal_rank_fusion([["a", "b", "c"], ["b", "a", "d"]], k=60)
    assert [key for key, _ in fused][:2] in (["a", "b"], ["b", "a"])
    assert dict(fused)["a"] > dict(fused)["d"]
    assert fused[0][1] <= 2 / 61 + 1e-9
