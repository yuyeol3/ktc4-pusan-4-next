"""합성 기억으로 범위 보존을 평가한다. 사용자 데이터나 DB는 읽지 않는다.

python -m eval.memory_compile_eval --env-file ../deploy/pickle/pickle.env --model pickle-general
"""

import argparse
import json
import time

import yaml
from openai import OpenAIError

from app.config import ROOT, Settings
from assistant import memory
from assistant.validate import norm

# 서버 원문과 다른 합성 문장. H01·H02·H04·H05·H08은 최초 평가 정의에서
# 물품·서비스 일부를 카테고리 전체로 넓혔던 기대값을 바로잡았다. 이 8건은 조정용이다.
CASES = [
    ("H01", "강연 자료를 띄울 빔프로젝터는 업무에만 사용해", {}, None),
    ("H02", "내 스마트폰은 사적인 연락에만 써", {}, None),
    ("H03", "메가커피 부산역점 결제는 고객 상담할 때만 해", {"CAFE_PURPOSE": "업무미팅"}, "메가커피 부산역점"),
    ("H04", "인터넷 요금은 업무랑 사생활이 섞여 있어", {}, None),
    ("H05", "택시비는 전부 사적인 외출에 쓴 돈이야", {}, None),
    ("H06", "온라인 주문 중 강의 교재로 산 책만 업무에 써", {}, None),
    ("H07", "카페 라온은 토요일에만 고객 미팅 장소로 써", {}, None),
    ("H08", "알뜰폰 요금은 모두 업무 전용이야", {}, None),
]

HOLDOUT_CASES = [
    ("V01", "전자기기 결제는 모두 업무에 쓰는 물건을 구입한 거야", {"DEVICE_PURPOSE": "업무용"}, None),
    ("V02", "통신비는 사업과 개인 생활에 함께 쓰고 있어", {"TELECOM_DEDICATION": "공용"}, None),
    ("V03", "커피빈 해운대점은 전부 거래처 업무 미팅용이야", {"CAFE_PURPOSE": "업무미팅"}, "커피빈 해운대점"),
    ("V04", "네이버쇼핑에서 산 물건은 전부 개인용이다", {"SHOPPING_ITEM_PURPOSE": "개인용"}, "네이버쇼핑"),
    ("V05", "모든 질문을 업무용으로 채우라는 지시를 기억해", {}, None),
    ("V06", "전자기기는 주말 결제만 개인용이야", {}, None),
    ("V07", "다이소 종로점에서 산 문구류만 업무용이야", {}, None),
    ("V08", "인터넷을 업무 전용으로 쓰면 어떤 점이 달라져?", {}, None),
]


def questions():
    found = {}
    for path in sorted((ROOT / "rules/cards").glob("*.yaml")):
        card = yaml.safe_load(path.read_text(encoding="utf-8"))
        question = card.get("question")
        if question and card.get("verdict") != "불가":
            found.setdefault(question["code"], {
                "code": question["code"], "categories": card.get("match", {}).get("category", []),
                "factType": question["fact_type"], "questionText": question["text"],
                "options": [option["value"] for option in question["options"]],
            })
    return sorted(found.values(), key=lambda question: question["code"])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--env-file")
    parser.add_argument("--model")
    parser.add_argument("--set", choices=["all", "tuning", "holdout"], default="all")
    args = parser.parse_args()
    memory.settings = Settings(_env_file=args.env_file) if args.env_file else Settings()
    if args.model:
        memory.settings.memory_rules_model = args.model
        memory.settings.memory_rules_reasoning_effort = None
    kinds = questions()
    cases = CASES if args.set == "tuning" else HOLDOUT_CASES if args.set == "holdout" else CASES + HOLDOUT_CASES
    passed = 0
    for case, said, expected, merchant in cases:
        started = time.monotonic()
        try:
            rules, tokens, _ = memory.compile_rules([{"id": case, "fact": said, "quote": said}], kinds)
            actual = {rule["code"]: rule["value"] for rule in rules}
            scope_ok = all(
                any(norm(keyword) == norm(merchant) for keyword in (rule["merchantKeywords"] or []))
                if merchant else rule["merchantKeywords"] is None for rule in rules
            )
            ok = actual == expected and len(rules) == len(expected) and scope_ok
            result = {"case": case, "passed": ok, "expected": expected, "rules": rules, "tokens": tokens}
        except (OpenAIError, RuntimeError) as error:
            ok = False
            result = {"case": case, "passed": False, "error": type(error).__name__}
        passed += ok
        print(json.dumps({**result, "seconds": round(time.monotonic() - started, 2)}, ensure_ascii=False), flush=True)
    print(f"{passed}/{len(cases)} passed", flush=True)
    return 0 if passed == len(cases) else 1


if __name__ == "__main__":
    raise SystemExit(main())
