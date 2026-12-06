from app.asr.volcengine_doubao import normalize_audio_format, parse_doubao_response


def test_parse_doubao_response_with_diarization_and_timestamps():
    payload = {
        "result": {
            "text": "大家好。Hello world。",
            "utterances": [
                {
                    "text": "大家好，开始评审。",
                    "start_time": 1200,
                    "end_time": 4500,
                    "additions": {"speaker": "spk_a"},
                },
                {
                    "text": "Hello world, let's check API.",
                    "start_time": 5000,
                    "end_time": 9800,
                    "additions": {"speaker": "spk_b"},
                },
                {
                    "text": "没问题，继续。",
                    "start_time": 10200,
                    "end_time": 12000,
                    "additions": {"speaker": "spk_a"},
                },
            ],
        },
    }
    res = parse_doubao_response(payload)
    assert res.speakers_count == 2
    assert len(res.utterances) == 3
    assert res.utterances[0].speaker == "Speaker 1"
    assert res.utterances[1].speaker == "Speaker 2"
    assert res.utterances[2].speaker == "Speaker 1"
    assert res.utterances[1].start_ms == 5000


def test_parse_doubao_response_fallback_to_full_text():
    payload = {"result": {"text": "单段无分句文本", "utterances": []}}
    res = parse_doubao_response(payload)
    assert res.speakers_count == 1
    assert len(res.utterances) == 1
    assert res.utterances[0].text == "单段无分句文本"


def test_normalize_audio_format():
    assert normalize_audio_format(".M4A") == "m4a"
    assert normalize_audio_format("wav") == "wav"
    assert normalize_audio_format("unknown") == "m4a"
