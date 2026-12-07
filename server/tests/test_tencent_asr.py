import json

from app.asr.base import VoiceprintSample
from app.asr.tencent_asr import TencentASRProvider, build_tc3_headers, parse_tencent_result
from app.config import Settings


def test_build_tc3_headers_format():
    headers = build_tc3_headers(
        secret_id="AKID_TEST",
        secret_key="SECRET_TEST",
        action="CreateRecTask",
        payload_str='{"EngineModelType":"16k_zh_en_2.0"}',
        timestamp=1733500000,
    )
    assert headers["X-TC-Action"] == "CreateRecTask"
    assert headers["X-TC-Version"] == "2019-06-14"
    assert headers["Authorization"].startswith("TC3-HMAC-SHA256 Credential=AKID_TEST/")
    assert "SignedHeaders=content-type;host;x-tc-action" in headers["Authorization"]


def test_parse_tencent_result_with_named_and_numeric_speakers():
    data = {
        "Status": 2,
        "ResultDetail": [
            {
                "FinalSentence": "大家好，我们今天讨论架构。",
                "StartMs": 500,
                "EndMs": 3200,
                "SpeakerId": "张三",
            },
            {
                "FinalSentence": "OK, let's review the API.",
                "StartMs": 3500,
                "EndMs": 6000,
                "SpeakerId": 0,
            },
            {
                "FinalSentence": "没问题。",
                "StartMs": 6200,
                "EndMs": 7100,
                "SpeakerId": 1,
            },
        ],
    }
    res = parse_tencent_result(data)
    assert res.speakers_count == 3
    assert res.utterances[0].speaker == "张三"
    assert res.utterances[1].speaker == "Speaker 1"
    assert res.utterances[2].speaker == "Speaker 2"
    assert res.utterances[0].start_ms == 500


def test_build_create_payload_switches_to_role_diarization_when_voiceprints_present():
    settings = Settings(
        tencent_secret_id="AKID_TEST",
        tencent_secret_key="SECRET_TEST",
        tencent_asr_engine="16k_zh_en_2.0",
    )
    provider = TencentASRProvider(settings)

    plain = provider._build_create_payload(audio_url="https://tos/a.m4a", voiceprints=[])
    assert plain["SpeakerDiarization"] == 1
    assert "Extra" not in plain

    with_vp = provider._build_create_payload(
        audio_url="https://tos/a.m4a",
        voiceprints=[VoiceprintSample(name="我", audio_url="https://tos/vp1.m4a")],
    )
    assert with_vp["SpeakerDiarization"] == 3
    extra = json.loads(with_vp["Extra"])
    assert extra["SpeakerRoleInfo"] == [{"RoleName": "我", "RoleAudioUrl": "https://tos/vp1.m4a"}]


def test_16k_zh_keeps_diarization_1_even_when_local_voiceprints_exist():
    settings = Settings(
        tencent_secret_id="AKID_TEST",
        tencent_secret_key="SECRET_TEST",
        tencent_asr_engine="16k_zh",
    )
    provider = TencentASRProvider(settings)
    payload = provider._build_create_payload(
        audio_url="https://tos/a.m4a",
        voiceprints=[VoiceprintSample(name="我", audio_url="https://tos/vp1.m4a")],
    )
    assert payload["SpeakerDiarization"] == 1
    assert "Extra" not in payload
