"""규칙 분류기가 못 정한 카드 가맹점의 업종을 채팅 모델(pickle 자체 서빙 pickle-general)에 묻는다.

pickle 게이트웨이에는 /v1/decisions 가 없어 확률을 받을 수 없다. 보기 안에서 업종을 1~3개 받고
confidence 와 known 은 비운다. 백엔드는 추천 후보(suggestions)만 화면에 쓴다.
자체 서빙 모델은 동시 요청을 4개쯤만 받아 가맹점을 묶어서 묻는다(settings.classify_batch_size).
답은 JSON 이 아니라 `번호: 업종, 업종` 줄로 받는다. JSON 은 들여쓰기 공백이 출력 토큰의 대부분이라 묶음 하나가 두 배 느렸다.
"""

import re
import time
from concurrent.futures import ThreadPoolExecutor, wait

import httpx

from app.config import settings
from classify.decisions import SPEC, VALUES, logger

SYSTEM = (
    SPEC["instructions"]
    + "\n\n업종 보기(값: 설명):\n"
    + "\n".join(f"- {c['value']}: {c['description']}" for c in SPEC["choices"])
    + "\n\n가맹점마다 알맞은 업종을 가장 그럴듯한 것부터 1~3개 고르세요. 업종은 보기의 값을 그대로 씁니다."
    + "\n답은 가맹점마다 한 줄씩 `번호: 업종, 업종` 형식으로만 쓰고 다른 말은 쓰지 않습니다. 예: `0: 카페, 음식점`"
)
LINE = re.compile(r"^\s*(\d+)\s*[:.)]\s*(.+)$")
pool = ThreadPoolExecutor(max_workers=settings.classify_concurrency)
http = httpx.Client(timeout=settings.classify_call_timeout)


def url(base: str) -> str:
    return base.rstrip("/").removesuffix("/v1") + "/v1/chat/completions"


def build_body(batch: list[dict], model: str) -> dict:
    merchants = "\n\n".join(
        f"{i}번\n" + SPEC["input_template"].format(merchantRaw=item["merchantRaw"], merchantNorm=item["merchantNorm"])
        for i, item in enumerate(batch)
    )
    return {"model": model, "messages": [{"role": "system", "content": SYSTEM}, {"role": "user", "content": merchants}]}


def parse(payload: dict, size: int) -> list[dict | None]:
    """요청 순서대로 돌려준다. 답 줄이 없거나 보기 밖 값만 있는 가맹점은 None 이다."""
    by_id: dict[int, list[str]] = {}
    for line in (payload["choices"][0]["message"]["content"] or "").splitlines():
        m = LINE.match(line.strip("` "))
        if m:
            by_id.setdefault(int(m.group(1)), [c.strip(" `'\"") for c in re.split(r"[,/]", m.group(2))])
    results = []
    for i in range(size):
        ranked = list(dict.fromkeys(c for c in by_id.get(i, []) if c in VALUES))[:3]
        results.append({"category": ranked[0], "confidence": None, "known": None, "suggestions": ranked,
                        "refused": False} if ranked else None)
    return results


def send(batch: list[dict]) -> list[dict | None]:
    res = http.post(url(settings.classify_base_url), json=build_body(batch, settings.classify_model),
                    headers={"Authorization": f"Bearer {settings.classify_api_key}"})
    res.raise_for_status()
    return parse(res.json(), len(batch))


def classify_all(items: list[dict]) -> tuple[list[dict | None], list[str]]:
    """decisions.classify_all 과 같은 약속이다. 묶음 하나가 실패하거나 마감을 넘기면 그 묶음 전체가 None 이다."""
    start = time.monotonic()
    size = settings.classify_batch_size
    batches = [items[i:i + size] for i in range(0, len(items), size)]
    futures = [pool.submit(send, batch) for batch in batches]
    done, _ = wait(futures, timeout=settings.classify_deadline)
    results, failed, late = [], 0, []
    for batch, future in zip(batches, futures):
        if future not in done:
            future.cancel()
            late += [item["merchantNorm"] for item in batch]
            results += [None] * len(batch)
        elif future.exception():
            failed += len(batch)
            results += [None] * len(batch)
        else:
            results += [{"merchantNorm": item["merchantNorm"], **r} if r else None
                        for item, r in zip(batch, future.result())]
    unanswered = sum(1 for r in results if r is None) - failed - len(late)
    # 가맹점 이름은 남기지 않는다.
    logger.info("classify chat items=%d batches=%d ok=%d unanswered=%d failed=%d timed_out=%d elapsed_ms=%d",
                len(items), len(batches), len(items) - unanswered - failed - len(late), unanswered, failed,
                len(late), (time.monotonic() - start) * 1000)
    return results, late
