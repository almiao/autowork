from __future__ import annotations

import json
import os
import subprocess
import sys
import tempfile
from typing import Any

import httpx
import numpy as np
import sherpa_onnx


def _decode_to_f32_mono_16k(
    *,
    ffmpeg_path: str,
    input_path: str,
    start_sec: float | None = None,
    duration_sec: float | None = None,
) -> np.ndarray:
    cmd = [ffmpeg_path, "-hide_banner", "-loglevel", "error"]
    if start_sec is not None and start_sec > 0:
        cmd += ["-ss", f"{start_sec:.3f}"]
    cmd += ["-i", input_path]
    if duration_sec is not None and duration_sec > 0:
        cmd += ["-t", f"{duration_sec:.3f}"]
    cmd += ["-ac", "1", "-ar", "16000", "-f", "f32le", "pipe:1"]

    proc = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=45)
    if proc.returncode != 0:
        err = proc.stderr.decode("utf-8", errors="replace").strip()
        raise RuntimeError(f"ffmpeg decode failed (rc={proc.returncode}): {err[:240]}")
    if not proc.stdout:
        return np.zeros(0, dtype=np.float32)
    return np.frombuffer(proc.stdout, dtype=np.float32)


def _download_to_temp_file(url: str) -> str:
    """
    Stream remote HTTPS audio via httpx into a temp file before invoking static ffmpeg.
    Avoids static-glibc DNS/TLS SIGSEGV issues on older Linux distros while keeping RAM flat.
    """
    tmp = tempfile.NamedTemporaryFile(suffix=".audio", delete=False)
    tmp_path = tmp.name
    try:
        with httpx.Client(timeout=httpx.Timeout(30.0, read=180.0), follow_redirects=True) as client:
            with client.stream("GET", url) as resp:
                resp.raise_for_status()
                for chunk in resp.iter_bytes(chunk_size=64 * 1024):
                    if chunk:
                        tmp.write(chunk)
        tmp.close()
        return tmp_path
    except Exception:
        tmp.close()
        try:
            os.unlink(tmp_path)
        except OSError:
            pass
        raise


def _extract_embedding(
    extractor: sherpa_onnx.SpeakerEmbeddingExtractor,
    samples: np.ndarray,
) -> list[float]:
    if samples.size < 4000:  # < 0.25s is too short for a stable voiceprint
        raise ValueError("Audio clip too short for voiceprint extraction (<0.25s)")
    stream = extractor.create_stream()
    stream.accept_waveform(16000, samples.tolist())
    stream.input_finished()
    emb = np.array(extractor.compute(stream), dtype=np.float32)
    norm = float(np.linalg.norm(emb))
    if norm > 1e-12:
        emb = emb / norm
    return [round(float(x), 6) for x in emb]


def main() -> None:
    req: dict[str, Any] = json.loads(sys.stdin.read())
    op = req["op"]
    model_path = req["model_path"]
    ffmpeg_path = req.get("ffmpeg_path") or "ffmpeg"

    cfg = sherpa_onnx.SpeakerEmbeddingExtractorConfig(
        model=model_path,
        num_threads=1,
        provider="cpu",
    )
    extractor = sherpa_onnx.SpeakerEmbeddingExtractor(cfg)

    if op == "extract_file":
        samples = _decode_to_f32_mono_16k(
            ffmpeg_path=ffmpeg_path,
            input_path=req["file_path"],
            start_sec=0.0,
            duration_sec=float(req.get("max_duration_sec", 45.0)),
        )
        embedding = _extract_embedding(extractor, samples)
        sys.stdout.write(json.dumps({"embedding": embedding, "samples": int(samples.size)}))
        return

    if op == "identify_speakers":
        audio_source = req["audio_url"]
        windows: dict[str, list[list[int]]] = req["windows"]
        embeddings: dict[str, list[float]] = {}
        errors: dict[str, str] = {}

        temp_download: str | None = None
        if audio_source.startswith("http://") or audio_source.startswith("https://"):
            temp_download = _download_to_temp_file(audio_source)
            local_input = temp_download
        else:
            local_input = audio_source

        try:
            for speaker, clips in windows.items():
                chunks: list[np.ndarray] = []
                for start_ms, end_ms in clips:
                    dur_sec = max(0.3, (end_ms - start_ms) / 1000.0)
                    try:
                        arr = _decode_to_f32_mono_16k(
                            ffmpeg_path=ffmpeg_path,
                            input_path=local_input,
                            start_sec=start_ms / 1000.0,
                            duration_sec=dur_sec,
                        )
                        if arr.size > 0:
                            chunks.append(arr)
                    except Exception as exc:
                        errors[speaker] = str(exc)

                if chunks:
                    merged = np.concatenate(chunks)
                    try:
                        embeddings[speaker] = _extract_embedding(extractor, merged)
                    except Exception as exc:
                        errors[speaker] = str(exc)
        finally:
            if temp_download:
                try:
                    os.unlink(temp_download)
                except OSError:
                    pass

        sys.stdout.write(json.dumps({"embeddings": embeddings, "errors": errors}))
        return

    raise ValueError(f"Unknown voiceprint worker op: {op}")


if __name__ == "__main__":
    main()
