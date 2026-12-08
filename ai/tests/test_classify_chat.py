import json
import logging
import threading

import httpx
import pytest
from fastapi.testclient import TestClient

from app import main
from app.config import settings
from classify import chat

client = TestClient(main.app)


def items(n):
    return [{"merchantNorm": f"가게{i}", "merchantRaw": f"원문{i}"} for i in range(n)]


def reply(text):
    return {"choices": [{"message": {"content": text}}], "usage": {"total_tokens": 10}}


@pytest.fixture
def configured(monkeypatch):
    monkeypatch.setattr(settings, "classify_api_key", "test-key")
    monkeypatch.setattr(settings, "classify_base_url", "https://llm.example/v1")
    monkeypatch.setattr(settings, "classify_api", "chat")
    monkeypatch.setattr(settings, "classify_model", "pickle-general")


def test_요청은_보기_30개와_번호를_붙인_가맹점_묶음():
    body = chat.build_body(items(2), "pickle-general")

    system, user = body["messages"][0]["content"], body["messages"][1]["content"]
    assert body["model"] == "pickle-general" and "response_format" not in body
    assert system.count("\n- ") == 30 and "`번호: 업종, 업종`" in system
    assert user == ("0번\n가맹점 표기(원문): 원문0\n가맹점 표기(정규화): 가게0\n\n"
                    "1번\n가맹점 표기(원문): 원문1\n가맹점 표기(정규화): 가게1")


def test_답_줄을_번호로_맞추고_보기_밖_값과_중복은_뺀다():
    text = "```\n1: 카페, 음식점\n0: 없는업종, 편의점, 편의점, 카페, 음식점\n설명은 무시한다\n```"

    results = chat.parse(reply(text), 3)

    assert results[0] == {"category": "편의점", "confidence": None, "known": None,
                          "suggestions": ["편의점", "카페", "음식점"], "refused": False}
    assert results[1]["suggestions"] == ["카페", "음식점"]
    assert results[2] is None   # 답 줄이 없다


def test_보기_밖_값만_있으면_그_가맹점은_실패():
    assert chat.parse(reply("0: 없는업종"), 1) == [None]


def test_묶음마다_한_번씩_Bearer_로_보내고_HTTP_오류난_묶음은_null(configured, monkeypatch):
    monkeypatch.setattr(settings, "classify_batch_size", 2)
    seen = []

    def handler(request):
        body = json.loads(request.content)
        seen.append((str(request.url), request.headers["Authorization"]))
        if "원문2" in body["messages"][1]["content"]:
            return httpx.Response(429, json={"error": {"code": "rate_limit_concurrency"}})
        return httpx.Response(200, json=reply("0: 카페\n1: 음식점"))

    monkeypatch.setattr(chat, "http", httpx.Client(transport=httpx.MockTransport(handler)))

    results, timed_out = chat.classify_all(items(5))

    assert seen == [("https://llm.example/v1/chat/completions", "Bearer test-key")] * 3
    assert [r and r["category"] for r in results] == ["카페", "음식점", None, None, "카페"]
    assert results[0]["merchantNorm"] == "가게0" and timed_out == []


def test_마감을_넘긴_묶음은_null_이고_timedOut_에_담는다(configured, monkeypatch, caplog):
    monkeypatch.setattr(settings, "classify_batch_size", 2)
    monkeypatch.setattr(settings, "classify_deadline", 0.3)
    release = threading.Event()

    def send(batch):
        if batch[0]["merchantNorm"] == "가게2":
            release.wait(5)
        return [{"category": "카페", "confidence": None, "known": None, "suggestions": ["카페"], "refused": False}
                for _ in batch]

    monkeypatch.setattr(chat, "send", send)
    caplog.set_level(logging.INFO, logger="uvicorn.error")
    try:
        res = client.post("/classify/merchants", json={"items": items(3)})
    finally:
        release.set()

    assert res.status_code == 200 and res.json()["model"] == "pickle-general"
    assert [r and r["merchantNorm"] for r in res.json()["results"]] == ["가게0", "가게1", None]
    assert res.json()["results"][0]["confidence"] is None
    assert res.json()["timedOut"] == ["가게2"]
    assert "items=3 batches=2 ok=2 unanswered=0 failed=0 timed_out=1" in caplog.text
    assert "가게" not in caplog.text and "원문" not in caplog.text   # 가맹점 이름은 로그에 남기지 않는다
