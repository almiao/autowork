from app.asr.base import Utterance
from app.voiceprint.matcher import (
    assign_speaker_names,
    cosine_similarity,
    merge_embeddings,
    select_speaker_windows,
)


def test_cosine_similarity_basic():
    assert abs(cosine_similarity([1.0, 0.0], [1.0, 0.0]) - 1.0) < 1e-6
    assert abs(cosine_similarity([1.0, 0.0], [0.0, 1.0]) - 0.0) < 1e-6
    assert abs(cosine_similarity([1.0, 0.0], [-1.0, 0.0]) - (-1.0)) < 1e-6


def test_select_speaker_windows_prefers_longest_clips():
    utterances = [
        Utterance(speaker="Speaker 1", start_ms=0, end_ms=400, text="嗯"),
        Utterance(speaker="Speaker 1", start_ms=1000, end_ms=8000, text="这是一段比较长的发言内容"),
        Utterance(speaker="Speaker 1", start_ms=9000, end_ms=15000, text="这是第二段比较长的发言内容"),
        Utterance(speaker="Speaker 2", start_ms=16000, end_ms=22000, text="我是第二位发言人"),
    ]
    windows = select_speaker_windows(utterances, target_sec=12.0)
    assert "Speaker 1" in windows
    assert "Speaker 2" in windows
    # Skips the 400ms grunt when longer clips exist
    assert all((e - s) >= 800 for s, e in windows["Speaker 1"])
    assert windows["Speaker 2"] == [(16000, 22000)]


def test_assign_speaker_names_enforces_one_to_one_mapping():
    speaker_embs = {
        "Speaker 1": [0.98, 0.20, 0.0],
        "Speaker 2": [0.90, 0.43, 0.0],
        "Speaker 3": [0.0, 0.0, 1.0],
    }
    registered = [
        ("我", [1.0, 0.0, 0.0]),
        ("张三", [0.0, 0.0, 1.0]),
    ]
    mapping, scores = assign_speaker_names(speaker_embs, registered, threshold=0.70)
    # Speaker 1 has higher cosine similarity to "我" than Speaker 2, so only Speaker 1 gets "我"
    assert mapping == {"Speaker 1": "我", "Speaker 3": "张三"}
    assert "Speaker 2" not in mapping
    assert scores["Speaker 1"][0] == "我"


def test_merge_embeddings_returns_unit_vector():
    merged = merge_embeddings([1.0, 0.0], [0.0, 1.0])
    assert abs(merged[0] - 0.707107) < 1e-4
    assert abs(merged[1] - 0.707107) < 1e-4
