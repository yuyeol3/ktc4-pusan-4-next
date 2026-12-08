"""채팅 방식 분류(ai/classify/chat.py)를 평가셋에 돌려 채점한다. pickle 자체 서빙 모델(pickle-general)용이다.

    uv run --project ai python tools/exp_decision_cls/chat_eval.py <평가셋.jsonl> --batch 25 [--concurrency 4]

평가셋은 build_testset.py 의 한 줄 모양(raw, norm, label)이다. 키는 deploy/pickle/pickle.env 의 CLASSIFY_* 를 읽는다.
정답이 `기타` 인 건은 보기(choices.json, 기타 제외 판)에 없어 따로 센다.
"""
import argparse
import json
import os
import random
import sys
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
for line in (ROOT / "deploy/pickle/pickle.env").read_text(encoding="utf-8").splitlines():
    if line.startswith("CLASSIFY_") and "=" in line:
        k, v = line.split("=", 1)
        os.environ.setdefault(k, v)
os.environ["CLASSIFY_MODEL"] = os.environ.get("CLASSIFY_MODEL") or "pickle-general"
sys.path.insert(0, str(ROOT / "ai"))

from app.config import settings  # noqa: E402
from classify import chat  # noqa: E402


def run(items: list[dict], batch: int, concurrency: int) -> tuple[list, list[float], int]:
    batches = [items[i:i + batch] for i in range(0, len(items), batch)]
    tokens = [0]

    def one(b):
        body = chat.build_body([{"merchantRaw": it["raw"], "merchantNorm": it["norm"]} for it in b], settings.classify_model)
        t = time.monotonic()
        for attempt in range(5):
            res = chat.http.post(chat.url(settings.classify_base_url), json=body, timeout=60,
                                 headers={"Authorization": f"Bearer {settings.classify_api_key}"})
            if res.status_code != 429:
                break
            time.sleep(2 * (attempt + 1))
        res.raise_for_status()
        payload = res.json()
        tokens[0] += payload.get("usage", {}).get("total_tokens", 0)
        return chat.parse(payload, len(b)), time.monotonic() - t

    with ThreadPoolExecutor(concurrency) as pool:
        out = list(pool.map(one, batches))
    return [r for rs, _ in out for r in rs], [dt for _, dt in out], tokens[0]


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("testset")
    ap.add_argument("--batch", type=int, default=25)
    ap.add_argument("--concurrency", type=int, default=4)
    ap.add_argument("--seed", type=int, help="평가셋을 섞는다. 실제 업로드처럼 출처가 섞인 묶음을 만든다")
    ap.add_argument("--out")
    a = ap.parse_args()
    items = [json.loads(line) for line in Path(a.testset).read_text(encoding="utf-8").splitlines() if line.strip()]
    if a.seed is not None:
        random.Random(a.seed).shuffle(items)
    start = time.monotonic()
    results, latencies, tokens = run(items, a.batch, a.concurrency)
    wall = time.monotonic() - start
    scored = [(it, r) for it, r in zip(items, results) if it["label"] != "기타"]
    top1 = sum(1 for it, r in scored if r and r["category"] == it["label"])
    top3 = sum(1 for it, r in scored if r and it["label"] in r["suggestions"])
    missing = sum(1 for r in results if r is None)
    lat = sorted(latencies)
    print(f"model={settings.classify_model} batch={a.batch} seed={a.seed} n={len(items)} (기타 정답 {len(items) - len(scored)}건 제외 채점)")
    print(f"top1 {top1 / len(scored):.3f}  top3 {top3 / len(scored):.3f}  답 없음 {missing}")
    print(f"요청 {len(lat)}개 지연 p50 {lat[len(lat) // 2]:.1f}s 최대 {lat[-1]:.1f}s, 전체 {wall:.1f}s, 토큰 {tokens:,} (건당 {tokens / len(items):.0f})")
    if a.out:
        with open(a.out, "w", encoding="utf-8") as f:
            for it, r in zip(items, results):
                f.write(json.dumps({**it, "pred": r}, ensure_ascii=False) + "\n")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
