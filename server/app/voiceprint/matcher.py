from __future__ import annotations

import math

from app.asr.base import Utterance


def cosine_similarity(vec_a: list[float], vec_b: list[float]) -> float:
    if not vec_a or len(vec_a) != len(vec_b):
        return -1.0
    dot = 0.0
    norm_a = 0.0
    norm_b = 0.0
    for a, b in zip(vec_a, vec_b):
        dot += a * b
        norm_a += a * a
        norm_b += b * b
    if norm_a <= 1e-12 or norm_b <= 1e-12:
        return -1.0
    return dot / (math.sqrt(norm_a) * math.sqrt(norm_b))


def select_speaker_windows(
    utterances: list[Utterance],
    *,
    target_sec: float = 15.0,
    min_utterance_ms: int = 800,
    max_clips_per_speaker: int = 3,
    max_clip_ms: int = 12_000,
) -> dict[str, list[tuple[int, int]]]:
    """
    For each unique speaker in a transcript, select up to `max_clips_per_speaker`
    of their longest utterances totaling ~`target_sec` seconds for fast Range-based
    voiceprint extraction without downloading the full multi-hour audio file.
    """
    by_speaker: dict[str, list[tuple[int, int, int]]] = {}
    for u in utterances:
        start = max(0, int(u.start_ms))
        end = max(start, int(u.end_ms))
        dur = end - start
        if dur <= 0:
            continue
        by_speaker.setdefault(u.speaker, []).append((dur, start, end))

    target_ms = int(target_sec * 1000)
    selected: dict[str, list[tuple[int, int]]] = {}

    for speaker, items in by_speaker.items():
        # Prefer longer clean utterances (>= min_utterance_ms); fall back to whatever exists
        long_items = [x for x in items if x[0] >= min_utterance_ms]
        pool = sorted(long_items or items, key=lambda x: x[0], reverse=True)

        clips: list[tuple[int, int]] = []
        accum_ms = 0
        for dur, start, end in pool:
            if len(clips) >= max_clips_per_speaker or accum_ms >= target_ms:
                break
            use_dur = min(dur, max_clip_ms, max(target_ms - accum_ms, min_utterance_ms))
            clips.append((start, start + use_dur))
            accum_ms += use_dur

        if clips:
            selected[speaker] = sorted(clips, key=lambda c: c[0])

    return selected


def merge_embeddings(existing: list[float] | None, new_vec: list[float]) -> list[float]:
    """L2-normalized centroid blend so repeated speaker labeling sharpens accuracy over time."""
    if not existing or len(existing) != len(new_vec):
        return new_vec
    blended = [(a + b) * 0.5 for a, b in zip(existing, new_vec)]
    norm = math.sqrt(sum(x * x for x in blended))
    if norm <= 1e-12:
        return new_vec
    return [round(x / norm, 6) for x in blended]


def assign_speaker_names(
    speaker_embeddings: dict[str, list[float]],
    registered_voiceprints: list[tuple[str, list[float]]],
    *,
    threshold: float = 0.60,
) -> tuple[dict[str, str], dict[str, tuple[str, float]]]:
    """
    Greedy 1-to-1 best-match speaker assignment.
    Prevents two different speakers in the same meeting from both being assigned
    the same registered person's name.

    Returns:
        mapping: {original_speaker_label: matched_real_name}
        scores:  {original_speaker_label: (best_candidate_name, cosine_score)}
    """
    if not speaker_embeddings or not registered_voiceprints:
        return {}, {}

    best_per_speaker: dict[str, tuple[str, float]] = {}
    pairs: list[tuple[float, str, str]] = []

    for spk, emb in speaker_embeddings.items():
        best_name = ""
        best_score = -1.0
        for vp_name, vp_emb in registered_voiceprints:
            score = cosine_similarity(emb, vp_emb)
            if score > best_score:
                best_score = score
                best_name = vp_name
            if score >= threshold:
                pairs.append((score, spk, vp_name))
        if best_name:
            best_per_speaker[spk] = (best_name, round(best_score, 4))

    pairs.sort(key=lambda x: x[0], reverse=True)
    mapping: dict[str, str] = {}
    used_names: set[str] = set()

    for _score, spk, vp_name in pairs:
        if spk in mapping or vp_name in used_names:
            continue
        mapping[spk] = vp_name
        used_names.add(vp_name)

    return mapping, best_per_speaker
