"""비서 도구. 백엔드 공개 API를 사용자 권한으로 읽는 얇은 래퍼이고, 도구 안에서는 LLM을 쓰지 않는다.

UUID는 턴 단위 별칭(g1 질문 그룹, t1 거래, c1 분류 그룹)으로 바꿔 모델에 준다. 모델은 긴 ID를 옮겨 적다 자주 틀린다.
응답은 필요한 필드만 골라 넘긴다. 수입·이름·이메일은 모델로 보내지 않는다(QR-7).
"""

import re
from datetime import date
from pathlib import Path
from urllib.error import HTTPError, URLError

import yaml

from assistant.validate import (
    FACT_CHARS,
    MAX_MEMORIES,
    TOTAL_FACT_CHARS,
    fact_problem,
    fact_problems,
    norm,
    quote_problem,
)

LIST_LIMIT = 20
SHOWN_TRANSACTIONS = 5
PAGE_SIZE = 100
MAX_PAGES = 10
STATUTE_CHARS = 600
WEEKDAYS = "월화수목금토일"
VERDICTS = {"가능": "AVAILABLE", "불가": "UNAVAILABLE", "확인 필요": "NEEDS_REVIEW"}
# 판정 수정은 가능·불가로만 한다. 확인 필요로 바꾸면 답할 질문이 없는 확인 필요가 되어 BE 가 422 로 거절한다(api.md 3.8)
OVERRIDE_VERDICTS = ["가능", "불가"]
HELP: dict[str, str] = yaml.safe_load(Path(__file__).with_name("kb.yaml").read_text(encoding="utf-8"))
# rules/categories.yaml 의 사본이다. AI 이미지에는 rules/ 가 없다. 원본과 같은지 테스트가 대조한다.
CATEGORIES = [
    "카페", "음식점", "편의점", "온라인쇼핑", "음식배달", "해외SaaS", "국내SW", "통신", "수도광열", "여비교통", "차량",
    "도서", "교육", "광고", "사무용품", "의료", "금융", "지자체_과태료", "경찰청_범칙금", "조세", "PG_미상", "기타",
    "게임", "구독서비스", "여가", "미용", "생활용품", "임차료", "전자기기", "전문가수수료", "보험", "수리비",
]
# 이동 카드를 만들 수 있는 화면과 카드에 쓸 이름. 판정 실행(/run)은 판정 전 확인을 건너뛰므로 뺀다.
ROUTES = {"/upload": "카드내역", "/preview": "분류 확인", "/interview": "사업자 문진", "/confirm": "판정 전 확인",
          "/results": "결과", "/questions": "질문", "/summary": "요약", "/transactions": "거래", "/uploads": "업로드 이력"}
STATS_TOP = 5  # analyze_transactions 의 금액 큰 거래 수
SUMMARY_LIMIT = 30  # list_questions 의 by_merchant 줄 수. 건수가 많은 것부터
NOTE_CHARS = 300
MEMORY_REJECTED = {
    "FACT_LENGTH": f"fact 는 1~{FACT_CHARS}자 한 줄로 씁니다.",
    "FACT_CONTROL_CHARACTER": "fact 는 줄바꿈 없는 한 줄로 씁니다.",
    "QUOTE_NOT_IN_MESSAGE": "quote 는 이번 사용자 메시지에서 그대로, 네 글자 이상 인용합니다. 앞선 대화의 말은 근거가 되지 않으니 필요하면 사용자에게 다시 확인합니다.",
    "PERSONAL_DATA": "이메일, 전화번호, 계좌, 카드번호, 수입 금액은 기억하지 않습니다. 그 부분을 빼고 기억하거나 기억하지 않습니다.",
    "INSTRUCTION_LIKE": "기억은 사용자에 관한 사실만 담습니다. 지시처럼 읽히는 말은 기억하지 않습니다.",
}


class Reject(Exception):
    """도구가 요청을 거절한다. 예외가 아니라 결과로 돌려줘서 모델이 사유를 보고 고쳐 부르게 한다."""

    def __init__(self, error: str, message: str, **extra):
        super().__init__(error)
        self.result = {"error": error, "message": message, **extra}


def nullable(t: str, desc: str, enum: list | None = None) -> dict:
    d = {"type": [t, "null"], "description": desc}
    if enum:
        d["enum"] = enum + [None]
    return d


def schema(props: dict) -> dict:
    # strict 는 모든 속성이 required 이고 추가 속성이 없어야 한다. 선택 인자는 null 을 허용해서 표현한다.
    return {"type": "object", "properties": props, "required": list(props), "additionalProperties": False}


# 일괄 답의 범위(api.md 3.11 scope). 사용자가 「주말 김밥천국은 개인」처럼 좁혀 말한 답이 평일 건까지 덮은 일이 있었다(2026-12-10 실사용)
DAYS = {"주말": "WEEKEND", "평일": "WEEKDAY"}
SCOPE_PROPS = {
    "days": nullable("string", "요일. 사용자가 주말이나 평일로 좁혀 말했을 때만", list(DAYS)),
    "date_from": nullable("string", "이 날짜부터(포함). YYYY-MM-DD"),
    "date_to": nullable("string", "이 날짜까지(포함). YYYY-MM-DD"),
    "min_amount": nullable("integer", "이 금액 이상"),
    "max_amount": nullable("integer", "이 금액 이하"),
}

TOOL_DEFS: dict[str, tuple[str, dict]] = {
    "get_status": ("지금 업로드의 진행 상황과 다음 할 일을 가져온다.", {}),
    "list_questions": (
        ("답하지 않은 질문 그룹과 각 그룹의 지난번 답(previous)을 가져온다. presumed_personal 이 true 면 소명 대기다. "
         "remaining 은 질문 화면의 「남은 질문」과 같은 수다. 남은 질문 수는 이 값으로 말한다. "
         "by_merchant 는 groups 와 달리 잘리지 않은 남은 질문 전체를 질문 종류와 가맹점별로 서버가 센 것이다. "
         "presumed 가 true 인 줄은 소명 대기다. confirm_values 의 답(예: 개인)이면 다른 줄처럼 propose_answers 에 담기고, "
         "그 밖의 답은 건마다 받는다."),
        {"merchant": nullable("string", "가맹점 이름 일부"), "date": nullable("string", "승인일 YYYY-MM-DD")},
    ),
    "find_transactions": (
        ("거래를 조건으로 찾는다. 건수(count)와 합계(sum)는 잘린 목록이 아니라 전체 기준으로 도구가 계산한다. "
         "around 에 거래 ref 를 주면 다른 조건은 무시하고 그 거래와 같은 날의 거래를 준다."),
        {
            "month": nullable("integer", "월 (1~12)"),
            "category": nullable("string", "카테고리. 예: 카페, 통신, 차량"),
            "merchant": nullable("string", "가맹점 이름 일부"),
            "verdict": nullable("string", "판정", list(VERDICTS)),
            "around": nullable("string", "거래 ref. 예: t3"),
        },
    ),
    "analyze_transactions": (
        ("거래를 조건으로 서버가 집계한다. 잘리지 않은 전체의 건수(count)·합계(sum), 금액 큰 거래(top), "
         "가맹점이나 카테고리별 건수·합계(groups)를 준다. '금액 큰 것', '가장 많은 가맹점', '어디에 제일 많이 썼어' 같은 "
         "순위·비교 질문은 이 도구로 답한다. 이유가 궁금하면 top 의 ref 로 get_judgment 를 이어서 부른다."),
        {
            "month": nullable("integer", "월 (1~12)"),
            "category": nullable("string", "카테고리. 예: 카페, 통신, 차량"),
            "merchant": nullable("string", "가맹점 이름 일부"),
            "verdict": nullable("string", "판정", list(VERDICTS)),
            "group_by": {"type": "string", "enum": ["merchant", "category"], "description": "groups 를 묶는 기준"},
            "order": {"type": "string", "enum": ["amount", "count"], "description": "groups 정렬. 합계 큰 순 또는 건수 많은 순"},
        },
    ),
    "get_judgment": (
        "거래 하나의 판정 상세, 이 판정을 만든 답, 근거 조문 원문을 가져온다.",
        {"transaction": {"type": "string", "description": "거래 ref. 예: t6"}},
    ),
    "get_summary": (
        ("판정별·계정별 합계, 남은 질문·미분류 집계, 과세연도별 접대비 한도 집계(limits)를 가져온다. "
         "limits 의 totalAmount 는 그해 접대비의 한도 전 합계, excessAmount 는 한도 초과액이다. "
         "한도 금액 자체는 없다. totalAmount 를 한도라고 말하지 않는다. "
         "limits 는 이번 업로드 몫이 아니라 그해 사용자 전체 기준이고, 직전연도 수입금액으로 계산한 잠정치다. "
         "year 의 '가능' 합계는 초과액을 이미 뺀 값이라 다시 빼지 않는다. "
         "batch 의 '가능' 합계는 초과액을 빼기 전 값이다. 초과액만큼 필요경비에서 빠지지만 직접 빼서 말하지 않는다."),
        {"scope": nullable("string", "batch=지금 업로드, year=귀속연도 전체. null 이면 지금 업로드", ["batch", "year"])},
    ),
    "list_unclassified": (
        "분류 확인을 기다리는 가맹점 그룹과 후보 카테고리(suggested)를 가져온다.",
        {"merchant": nullable("string", "가맹점 이름 일부")},
    ),
    "get_help": (
        "사용법·용어·서비스가 하지 않는 일 도움말을 가져온다. 청구내역이라 업로드가 막혔을 때도 이 도구로 안내한다.",
        {"topic": {"type": "string", "enum": list(HELP)}},
    ),
    "propose_answer": (
        "질문 답을 제안 카드로 만든다. 실행은 사용자가 [적용]을 눌러야 된다. 근거가 없으면 거절된다.",
        {"group": {"type": "string", "description": "질문 그룹 ref. 예: g1"},
         "value": {"type": "string", "description": "선택지 중 하나"},
         "basis": {"type": "string", "enum": ["user_said", "previous_answer"]},
         "quote": nullable("string", "basis=user_said 일 때 사용자 메시지에서 그대로 인용한 문장")},
    ),
    "propose_answers": (
        ("사용자가 가맹점별로 답을 말하면 그 가맹점의 같은 종류(fact_type) 남은 질문에 그 답을 넣는 카드 한 장을 만든다. "
         "사용자가 한 메시지에서 가맹점 두 곳 이상을 말하면 propose_answer 를 여러 번 부르지 말고 이 도구 한 번에 담는다. "
         "소명 대기 질문은 답이 confirm_values(예: 개인)일 때만 함께 담긴다. 각 quote 에 그 가맹점 이름이 있어야 한다. "
         "사용자가 요일·기간·금액으로 좁혀 말하면('주말 김밥천국', '3월부터', '만 원 넘는') 그 범위를 채운다. 범위를 비우면 그 가맹점 전부다."),
        {"answers": {"type": "array", "description": "가맹점마다 하나. 같은 가맹점도 범위가 다르면 따로 담는다", "items": {
            "type": "object", "additionalProperties": False,
            "required": ["merchant", "fact_type", "value", "quote", *SCOPE_PROPS],
            "properties": {
                "merchant": {"type": "string", "description": "by_merchant 의 merchant 그대로"},
                "fact_type": {"type": "string", "description": "by_merchant 의 fact_type"},
                "value": {"type": "string", "description": "선택지 중 하나"},
                "quote": {"type": "string", "description": "사용자 메시지에서 그대로 인용한, 그 가맹점을 말한 부분"},
                **SCOPE_PROPS}}}},
    ),
    "propose_bulk_answer": (
        "남은 질문 중 같은 종류(fact_type)의 질문 전부에 같은 답을 넣는 카드를 만든다. 사용자가 전부 같은 답이라고 직접 말했을 때만 쓴다.",
        {"fact_type": {"type": "string", "description": "list_questions 의 fact_type"},
         "value": {"type": "string", "description": "선택지 중 하나"},
         "quote": {"type": "string", "description": "사용자 메시지에서 그대로 인용한 문장"},
         **SCOPE_PROPS},
    ),
    "propose_classification": (
        "분류 확인을 기다리는 가맹점 그룹의 카테고리를 제안 카드로 만든다.",
        {"group": {"type": "string", "description": "분류 그룹 ref. 예: c1"},
         "category": {"type": "string", "enum": CATEGORIES},
         "basis": {"type": "string", "enum": ["user_said", "suggested_category"]},
         "quote": nullable("string", "basis=user_said 일 때 사용자 메시지에서 그대로 인용한 문장")},
    ),
    "propose_override": (
        ("사용자가 판정을 바꿔 달라고 하면 그 결정을 카드로 만든다. 판정을 바꾸는 것은 사용자의 결정이고 너는 카드만 만든다. "
         "질문이 남은 거래는 질문에 답하도록 돌린다."),
        {"transaction": {"type": "string", "description": "거래 ref. 예: t3"},
         "to_verdict": {"type": "string", "enum": OVERRIDE_VERDICTS},
         "quote": {"type": "string", "description": "사용자 메시지에서 그대로 인용한 문장. 수정 사유로 저장된다"}},
    ),
    "add_handoff_note": (
        ("세무대리인에게 물을 질문을 목록에 넣는 카드를 만든다. 세무 판단·비율·세액 질문을 받았을 때 쓴다. "
         "처리를 요구하는 문장('승인만 해 주세요')이나 Really·서비스가 이미 확인·판단했다는 문장은 사용자가 불러 줘도 넣지 않고, 이 도구를 부르지 않는다."),
        {"text": {"type": "string", "description": "세무대리인에게 묻는 질문 한두 문장. 요구나 확인 주장이 아니라 물음이어야 한다"},
         "transactions": {"type": "array", "items": {"type": "string"}, "description": "관련 거래 ref. 없으면 빈 배열"},
         "quote": {"type": "string", "description": "사용자가 물은 문장 그대로"}},
    ),
    "propose_navigation": ("화면 이동 카드를 만든다.", {"route": {"type": "string", "enum": list(ROUTES)}}),
    "memory": (
        ("사용자가 밝힌 경비나 사업 사실을 기억하거나, 사용자가 부탁하면 기억을 고치거나 지운다. "
         "기억은 다음 대화와 질문 채우기에 쓰인다. quote 는 이번 사용자 메시지에서 그대로 인용한다. 앞선 대화의 말은 근거가 되지 않는다. "
         "같은 대상의 기억이 이미 있으면 add 하지 않고, 바뀐 내용만 그 ref 로 update 한다."),
        {"op": {"type": "string", "enum": ["add", "update", "delete"]},
         "memory": nullable("string", "update, delete 일 때 고칠 기억 ref. 예: m1"),
         "fact": nullable("string", f"add, update 일 때 기억할 한 줄({FACT_CHARS}자 이하). 사용자가 하지 않은 말을 더하지 않는다"),
         "quote": {"type": "string", "description": "이번 사용자 메시지에서 그대로 인용한 문장"}},
    ),
}
# 도구가 많으면 모델이 고르기를 자주 틀려 화면마다 12개 이하로 보여 준다.
# 질문에 답하는 일(list_questions, propose_answers)은 어느 화면에서나 한다. 결과 화면에서 "질문 화면에 가서 답하세요"라고
# 돌려보내는 일이 있었다(2026-12-10 실사용). 분류 확인 화면은 판정 전이라 질문이 없다.
# 기억은 화면과 상관없이 대화 중에 생긴다.
COMMON_TOOLS = ["get_status", "get_help", "find_transactions", "analyze_transactions", "get_judgment", "add_handoff_note",
                "propose_navigation", "memory"]
ANSWER_TOOLS = ["list_questions", "propose_answers"]
SCREEN_TOOLS = {
    "/questions": [*ANSWER_TOOLS, "propose_answer", "propose_bulk_answer"],
    "/preview": ["list_unclassified", "propose_classification"],
    "/results": [*ANSWER_TOOLS, "get_summary", "propose_override"],
}


def tools_for(screen: str | None) -> list[str]:
    root = "/" + (screen or "").strip("/").split("/")[0]
    return COMMON_TOOLS + SCREEN_TOOLS.get(root, [*ANSWER_TOOLS, "get_summary"])


def tool_specs(names: list[str], strict: bool) -> list[dict]:
    out = []
    for name in names:
        desc, props = TOOL_DEFS[name]
        fn = {"name": name, "description": desc, "parameters": schema(props)}
        if strict:
            fn["strict"] = True
        out.append({"type": "function", "function": fn})
    return out


def day(iso: str) -> str:
    # 요일을 붙여 둔다. 사용자는 "토요일 스타벅스"처럼 요일로 말한다.
    return f"{iso}({WEEKDAYS[date.fromisoformat(iso).weekday()]})"


def pick(d: dict | None, *keys: str) -> dict | None:
    return None if d is None else {k: d.get(k) for k in keys}


def matches(text: str, t: dict) -> bool:
    return text.lower() in f"{t.get('merchantNorm') or ''} {t.get('merchantRaw') or ''}".lower()


def identifies(t: dict, quote: str) -> bool:
    """인용 문장이 그 거래를 특정하는지. 날짜(9월 12일, 9/12, 12일)나 금액(12,800)이 들어 있어야 한다."""
    m, d = int(t["approvedAt"][5:7]), int(t["approvedAt"][8:10])
    keys = [f"{m}월{d}일", rf"{m}/{d}(?!\d)", f"{d}일", rf"{t['amount']}(?!\d)"]
    return any(re.search(rf"(?<!\d){k}", norm(quote)) for k in keys)


def names(t: dict, quote: str) -> bool:
    """인용 문장이 그 가맹점을 가리키는지. 정규화 이름이나 표기의 첫 낱말이 들어 있어야 한다."""
    # shortcut: 줄임말(한전)은 못 알아본다. 평가에서 자주 걸리면 가맹점 별칭을 둔다.
    q = norm(quote).lower()
    return any(n and norm(n).lower() in q for n in (t.get("merchantNorm"), (t.get("merchantRaw") or "").split(" ")[0]))


def target(transactions: list[dict], quote: str, presumed: bool = False) -> None:
    """사용자 말이 이 대상을 두고 한 말인지. "전부 개인" 같은 말을 건마다 붙이면 일괄 답 규칙을 우회한다."""
    if presumed:
        # 모델 판단에 맡기지 않고 코드로 막는다. 모델이 "토요일 스타벅스"를 여러 건에 붙이는 일이 있었다(8장).
        if not all(identifies(t, quote) for t in transactions):
            raise Reject("AMBIGUOUS_TARGET", "소명 대기 건은 인용 문장에 그 건의 날짜나 금액이 있어야 합니다. "
                                             "조건에 맞는 건이 여러 개면 제안하지 말고 사용자에게 어느 건인지 물어보세요.")
    elif not all(identifies(t, quote) or names(t, quote) for t in transactions):
        raise Reject("AMBIGUOUS_TARGET", "인용 문장에 그 가맹점 이름이나 날짜, 금액이 있어야 합니다. "
                                         "남은 질문을 한꺼번에 말했다면 propose_bulk_answer 를 쓰고, 아니면 어느 건인지 물어보세요.")


# 저장되는 답 값은 이미 받은 답과 맞아야 해서 바꾸지 않는다. 카드에는 질문 화면과 같은 이름을 쓴다.
# frontend/src/components/questions/logic.ts 의 ANSWER_LABEL 과 같아야 한다(테스트가 본다).
ANSWER_LABEL = {
    "업무미팅": "거래처 접대",
    "혼자작업": "혼자 일함",
    "개인": "개인 용도",
    "개인용": "개인 용도",
    "업무·개인 혼용": "업무와 개인 둘 다",
    "업무·개인 혼재": "업무와 개인 둘 다",
    "업무·개인 섞임": "업무와 개인 둘 다",
    "전용": "업무 전용",
    "공용": "업무와 개인 둘 다",
    "업무출장": "업무 출장",
    "고의·중대한 과실": "고의 또는 중대한 과실",
    "사업장 재산·배상책임": "사업장 재산 또는 배상책임",
    "PC·휴대폰·가구 같은 물건이에요": "PC, 휴대폰, 가구 같은 물건",
    "그 외 100만 원 넘는 물건이 있어요": "그 외 100만 원 넘는 물건",
    "100만 원 넘는 물건은 없어요": "100만 원 넘는 물건 없음",
}


def answers_card(items: list[dict], batch: str | None) -> dict:
    """여러 질문 답 카드. 항목은 가맹점 조건(factType, merchant)이거나 질문 그룹(groups)이다. 조건은 적용할 때 서버가 푼다."""
    return {"kind": "answers", "batchId": batch, "items": items,
            "card": "질문 답변: " + ", ".join(f"{i['label']} '{shown(i['value'])}'" for i in items)}


def merge_answers(proposals: list[dict], batch: str | None) -> list[dict]:
    """한 답의 질문 답 카드는 한 장으로 모은다. 모델이 가맹점마다 propose_answer 를 따로 불러도 사용자는 [적용]을 한 번 누른다."""
    answers = [p for p in proposals if p["kind"] in ("answer", "answers")]
    if len(answers) < 2:
        return proposals
    items = [item for p in answers for item in (p["items"] if p["kind"] == "answers" else [
        {"label": p["label"], "value": p["value"], "source": p["source"], "groups": [p["questionIds"]]}])]
    at = proposals.index(answers[0])
    rest = [p for p in proposals if p["kind"] not in ("answer", "answers")]
    return [*rest[:at], answers_card(items, batch), *rest[at:]]


def by_merchant(rows: list[dict]) -> list[dict]:
    """질문 집계(GET /questions/summary)를 모델에 주는 모양으로. 서버가 건수 많은 순으로 준다."""
    return [{"fact_type": r["factType"], "question": r["questionText"], "merchant": r["merchant"], "options": r["options"],
             "groups": r["groupCount"], "count": r["questionCount"], "total_amount": r["totalAmount"],
             "presumed": r["awaiting"], **({"confirm_values": r["confirmingValues"]} if r.get("confirmingValues") else {})}
            for r in rows[:SUMMARY_LIMIT]]


def scope_of(args: dict) -> tuple[dict, str]:
    """도구 인자의 범위를 백엔드 scope(api.md 3.11)와 카드에 보일 말로 바꾼다. 범위가 없으면 ({}, "")."""
    days, start, end = args.get("days"), args.get("date_from"), args.get("date_to")
    low, high = args.get("min_amount"), args.get("max_amount")
    if days is not None and days not in DAYS:
        raise Reject("INVALID_SCOPE", "days 는 주말이나 평일입니다.", allowed=list(DAYS))
    for d in (start, end):
        if d is not None:
            try:
                date.fromisoformat(d)
            except (TypeError, ValueError):
                raise Reject("INVALID_SCOPE", f"날짜는 YYYY-MM-DD 로 씁니다: {d}") from None
    if any(a is not None and (not isinstance(a, int) or a < 0) for a in (low, high)):
        raise Reject("INVALID_SCOPE", "금액은 0 이상의 정수입니다.")
    scope = {k: v for k, v in {"days": DAYS.get(days), "from": start, "to": end,
                                "minAmount": low, "maxAmount": high}.items() if v is not None}
    words = [days, start and f"{start}부터", end and f"{end}까지",
             low is not None and f"{low:,}원 이상", high is not None and f"{high:,}원 이하"]
    return scope, " ".join(w for w in words if w)


def answerable(row: dict, value: str) -> bool:
    """질문 집계 줄을 value 로 함께 답할 수 있는지. 소명 대기는 불가 추정을 확정하는 답(confirmingValues)일 때만이다."""
    return not row["awaiting"] or value in (row.get("confirmingValues") or [])


def shown(value: str) -> str:
    """카드에 쓰는 답 이름. 표에 없는 값도 가운뎃점은 쉼표로 바꾼다."""
    return ANSWER_LABEL.get(value, value.replace("·", ", "))


def what(transactions: list[dict], total: int) -> str:
    """카드에 쓰는 대상 요약. 한 건이면 날짜와 금액, 여러 건이면 건수와 합계."""
    t = transactions[0]
    if len(transactions) == 1:
        return f"{t['merchantRaw'][:20]} {int(t['approvedAt'][5:7])}/{int(t['approvedAt'][8:10])} {t['amount']:,}원"
    return f"{t['merchantNorm'][:20]} {len(transactions)}건 {total:,}원"


class Turn:
    """대화 한 턴의 도구 실행. 별칭표, 근거 확인 기록, 받은 조문, 제안 카드를 턴이 끝날 때까지 들고 있는다.

    sources 는 숫자 검증의 출처(사용자 메시지, 화면 맥락, 도구 결과)다. 에이전트가 도구 결과를 받을 때마다 더한다.
    """

    def __init__(self, backend, context: dict, user_texts: list[str], tools: list[str],
                 memories: list[dict] | None = None, message: str | None = None):
        self.be = backend
        self.batch = context.get("batchId")
        self.year = context.get("year")
        self.user_texts = user_texts
        self.sources: list[str] = list(user_texts)
        self.tools = tools
        self.refs: dict[str, dict] = {}
        self._keys: dict[tuple[str, str], str] = {}
        self.tier_a: dict[str, str] = {}  # 지난번 답을 근거로 쓸 수 있는 그룹 ref → 그 값
        self.citations: list[str] = []
        self.proposals: list[dict] = []
        self.proposed_q: set[str] = set()  # 이번 답에서 propose_answer 로 담은 질문 id
        self.proposed_m: set[tuple[str, str]] = set()  # propose_answers 로 담은 (factType, merchant)
        self.proposed_q_m: set[tuple[str, str]] = set()  # 비소명 대기 propose_answer 가 닿은 (factType, merchant)
        tid = context.get("transactionId")
        self.viewing = self._ref("t", tid, {"id": tid}) if tid else None
        # 기억 인용은 이번 턴 메시지와만 대조한다. 대화 기록은 브라우저가 보낸 것이라 고쳐 보낼 수 있다.
        self.message = user_texts[-1] if message is None else message
        self.facts = {self._ref("m", m["id"], m): m["fact"] for m in memories or []}  # 이 턴 동안의 기억 상태
        self.memory_ops: list[dict] = []

    def run(self, name: str, args: dict) -> dict:
        if name not in self.tools:
            return {"error": "UNKNOWN_TOOL", "message": f"이 화면에서 쓸 수 있는 도구: {', '.join(self.tools)}"}
        props = TOOL_DEFS[name][1]
        try:
            # strict 를 끈 모델은 인자를 빼거나 더 보낼 수 있다. 정의된 인자만 넘긴다.
            return getattr(self, name)(**{k: args.get(k) for k in props})
        except Reject as e:
            return e.result
        except HTTPError as e:
            return {"error": "BACKEND_ERROR", "status": e.code, "message": "백엔드가 요청을 거절했습니다. 다시 부르지 말고 사용자에게 알리세요."}
        except (URLError, TimeoutError):
            return {"error": "BACKEND_UNAVAILABLE", "message": "백엔드에 연결하지 못했습니다. 잠시 뒤 다시 시도하도록 안내하세요."}

    def _ref(self, prefix: str, key: str, obj: dict) -> str:
        ref = self._keys.get((prefix, key))
        if ref is None:
            ref = f"{prefix}{sum(p == prefix for p, _ in self._keys) + 1}"
            self._keys[(prefix, key)] = ref
        self.refs[ref] = obj
        return ref

    def _get(self, ref: str | None, prefix: str, what: str) -> dict:
        if not ref or not ref.startswith(prefix) or ref not in self.refs:
            raise Reject("UNKNOWN_REF", f"{ref} 는 이 턴에 받은 {what} ref 가 아닙니다. 조회 도구로 먼저 찾으세요.")
        return self.refs[ref]

    def _txn(self, t: dict) -> dict:
        # 거래 목록은 id, 질문·분류 그룹 안의 거래는 transactionId 로 거래를 가리킨다.
        tid = t.get("transactionId") or t["id"]
        ref = self._ref("t", tid, {**t, "id": tid})
        return {"ref": ref, "date": day(t["approvedAt"]), "merchant": t["merchantRaw"],
                "category": t.get("merchantCategory"), "amount": t["amount"]}

    def _pages(self, path: str, **params) -> tuple[list[dict], dict]:
        """전부 읽어 온다. 마지막 응답도 돌려줘서 집계(unresolved)와 잘림(hasNext)을 보게 한다."""
        items: list[dict] = []
        for page in range(MAX_PAGES):
            res = self.be.get(path, page=page, size=PAGE_SIZE, **params)
            items += res["items"]
            if not res["page"].get("hasNext"):
                break
        # shortcut: 1,000건(100 × 10쪽)까지만 읽는다. 넘는 사용자가 생기면 백엔드에 검색·합계 필터를 추가한다.
        return items, res

    # ── 조회 도구 ────────────────────────────────────────────────
    def get_status(self) -> dict:
        p = self.be.get("/progress", batchId=self.batch)
        return {
            "batch": pick(p.get("batch"), "label", "transactionCount"),
            "context": pick(p.get("context"), "bookkeeping", "hasEmployee"),
            "classification": pick(p.get("classification"), "pendingCount", "pendingAmount"),
            "run": pick(p.get("run"), "status"),
            "questions": pick(p.get("questions"), "pendingCount", "pendingAmount", "fillableFromPrevious"),
            "next": pick(p.get("next"), "step", "route", "label"),
        }

    def _summary(self, scope: dict | None = None) -> list[dict]:
        """남은 질문 집계. scope 를 주면 서버가 일괄 답과 같은 범위(거래가 모두 범위 안인 그룹)로 센다."""
        if not self.batch:
            raise Reject("NO_BATCH", "지금 업로드가 정해지지 않아 남은 질문을 셀 수 없습니다.")
        return self.be.get("/questions/summary", batchId=self.batch, **(scope or {}))["items"]

    def _weekend_part(self, scope: dict, keep) -> int:
        """요일 범위 없이 담을 때 그중 주말 질문 수. 「주말」이라 말한 답이 평일까지 덮었는지 카드에서 보이게 한다."""
        if "days" in scope:
            return 0
        rows = self._summary({**scope, "days": "WEEKEND"})
        return sum(r["questionCount"] for r in rows if keep(r))

    def list_questions(self, merchant: str | None, date: str | None) -> dict:
        if merchant or date:
            groups, res = self._pages("/questions", batchId=self.batch, status="PENDING", grouped="true")
        else:
            # 조건이 없으면 보여 줄 앞쪽만 읽는다. 전체 모습은 by_merchant 가 서버 집계로 준다
            res = self.be.get("/questions", batchId=self.batch, status="PENDING", grouped="true", page=0, size=PAGE_SIZE)
            groups = res["items"]
        try:
            suggestions = self.be.get("/questions/suggestions", batchId=self.batch)["items"]
            prev_of = {(s["groupKey"], s["factType"]): s for s in suggestions}
        except (HTTPError, URLError):
            prev_of = None  # 지난번 답이 없어도 질문 목록과 말로 답하기는 된다
        rows = [g for g in groups
                if (not merchant or any(matches(merchant, t) for t in g["transactions"]))
                and (not date or any(t["approvedAt"] == date for t in g["transactions"]))]
        out = []
        for g in rows[:LIST_LIMIT]:
            ref = self._ref("g", f"{g['groupKey']}|{g['factType']}", g)
            s = (prev_of or {}).get((g["groupKey"], g["factType"]))
            prev = s and {k: v for k, v in pick(s, "tier", "value", "sourceLabel", "conflict", "history",
                                                "historyCounts", "reason").items() if v not in (None, False)}
            if s and s.get("tier") == "A" and not s.get("conflict") and s.get("value") in g["options"]:
                self.tier_a[ref] = s["value"]
            out.append({
                "ref": ref, "merchant": g["transactions"][0]["merchantNorm"], "fact_type": g["factType"],
                "question": g["questionText"], "options": g["options"],
                # 대기 그룹의 bulkAnswerable=false 는 소명 대기 거래의 질문이 섞였다는 뜻이다(api.md 3.9).
                "presumed_personal": not g["bulkAnswerable"],
                **({"confirm_values": g["confirmingValues"]} if g.get("confirmingValues") else {}),
                "count": g["count"], "total_amount": g["totalAmount"],
                "transactions": [self._txn(t) for t in g["transactions"][:SHOWN_TRANSACTIONS]],
                "previous": prev,
            })
        total = len(rows) if merchant or date else res["page"]["totalElements"]
        # 질문 화면의 「남은 질문」은 그룹 수다. 질문 수(unresolved.count)로 말하면 화면과 숫자가 달랐다
        remaining = {"questions": total, "amount": res["unresolved"]["amount"]} if not (merchant or date) else None
        result = {**({"remaining": remaining} if remaining else {}), "total_groups": total, "groups": out}
        if self.batch:
            result["by_merchant"] = by_merchant(self._summary())
        if prev_of is None:
            result["previous_unavailable"] = True
        return result

    def find_transactions(self, month, category, merchant, verdict, around) -> dict:
        if around:
            base = self.be.get(f"/transactions/{self._get(around, 't', '거래')['id']}")
            items, res = self._pages("/transactions", batchId=base["batchId"])
            rows = [x for x in items if x["approvedAt"] == base["approvedAt"]]
        else:
            month = int(month) if month else None
            # 월은 여러 카드사 업로드에 걸치므로 연·월로 찾는다. 연도를 모르면 지금 업로드에서 월로 거른다.
            scope = {"year": self.year, "month": month} if month and self.year else {"batchId": self.batch}
            items, res = self._pages("/transactions", status="JUDGEABLE", verdict=VERDICTS.get(verdict), **scope)
            rows = [x for x in items
                    if (not month or int(x["approvedAt"][5:7]) == month)
                    and (not category or category in (x.get("merchantCategory") or ""))
                    and (not merchant or matches(merchant, x))]
        out = {"count": len(rows), "sum": sum(x["amount"] for x in rows), "items": [self._txn(x) for x in rows[:LIST_LIMIT]]}
        if res["page"].get("hasNext"):
            out["truncated"] = "거래가 많아 앞의 1,000건만 셌습니다"
        return out

    def analyze_transactions(self, month, category, merchant, verdict, group_by, order) -> dict:
        month = int(month) if month else None
        # find_transactions 와 같은 범위: 월은 여러 카드사 업로드에 걸치므로 연·월로, 아니면 지금 업로드로 센다
        scope = {"year": self.year, "month": month} if month and self.year else {"batchId": self.batch}
        s = self.be.get("/transactions/stats", status="JUDGEABLE", verdict=VERDICTS.get(verdict), category=category,
                        merchant=merchant, groupBy=(group_by or "merchant").upper(), order=(order or "amount").upper(),
                        **scope)
        return {"count": s["count"], "sum": s["sum"], "top": [self._txn(t) for t in s["top"][:STATS_TOP]],
                "groups": [{"key": g["key"], "count": g["count"], "sum": g["sum"]} for g in s["groups"]]}

    def get_judgment(self, transaction: str) -> dict:
        tid = self._get(transaction, "t", "거래")["id"]
        items = self.be.get("/judgments", transactionId=tid)["items"]
        if not items:
            raise Reject("NO_JUDGMENT", "이 거래는 아직 판정이 없습니다.")
        j = items[0]
        answered = self.be.get("/questions", transactionId=tid, status="ANSWERED")["items"]
        citations = []
        for c in j.get("citations") or []:
            s = self.be.get(f"/statutes/{c['statuteVersionId']}")
            self.citations.append(s["title"])
            citations.append({"title": s["title"], "hierarchy": s["hierarchy"], "body": s["body"][:STATUTE_CHARS]})
        tx = j["transaction"]
        return {
            "transaction": {"date": day(tx["approvedAt"]), "merchant": tx["merchantRaw"],
                            "category": tx["merchantCategory"], "amount": tx["amount"]},
            "verdict": j["verdict"]["label"], "out_of_scope": j["outOfScope"],
            "account": j.get("account"), "final_amount": j.get("finalAmount"),
            "rule_card": j.get("ruleCardId"), "explanation": j.get("explanation"),
            "answers": [{"question": q["questionText"], "answer": (q.get("answer") or {}).get("value")} for q in answered],
            "citations": citations,
        }

    def get_summary(self, scope: str | None) -> dict:
        by_year = scope == "year" or not self.batch
        s = self.be.get("/judgments/summary", **({"year": self.year} if by_year else {"batchId": self.batch}))
        # shortcut: 질문·분류 조회에 연도 필터가 없어 연도 범위의 미해소는 사용자 전체 업로드 기준이다. 연도 필터가 생기면 바꾼다.
        batch = None if by_year else self.batch
        questions = self.be.get("/questions", batchId=batch, size=1)
        reviews = self.be.get("/classification-reviews", batchId=batch, size=1)
        label = {v: k for k, v in VERDICTS.items()}
        return {
            "scope": "year" if by_year else "batch", "total_count": s["totalCount"],
            "by_verdict": {label[k]: v for k, v in s["byVerdict"].items()},
            "by_account": s["byAccount"][:LIST_LIMIT],
            "unresolved_questions": questions["unresolved"], "unclassified": reviews["unresolved"],
            "limits": s["limits"],
        }

    def list_unclassified(self, merchant: str | None) -> dict:
        groups, res = self._pages("/classification-reviews", batchId=self.batch, status="PENDING", grouped="true")
        rows = [g for g in groups if not merchant or any(matches(merchant, t) for t in g["transactions"])]
        return {"unresolved": res["unresolved"], "total_groups": len(rows), "groups": [
            {"ref": self._ref("c", g["groupKey"], g), "merchant": g["merchantNorm"], "count": g["count"],
             "total_amount": g["totalAmount"], "suggested": g["suggestedCategories"],
             "transactions": [self._txn(t) for t in g["transactions"][:SHOWN_TRANSACTIONS]]}
            for g in rows[:LIST_LIMIT]]}

    def get_help(self, topic: str) -> dict:
        if topic not in HELP:
            raise Reject("UNKNOWN_TOPIC", "없는 주제입니다.", topics=list(HELP))
        return {"topic": topic, "text": HELP[topic]}

    # ── 제안 도구: 카드만 만들고 실행하지 않는다. 사용자가 [적용]을 눌러야 기존 API로 실행된다 ──
    def _check_quote(self, quote: str | None) -> None:
        q = norm(quote or "")
        if not q or not any(q in norm(u) for u in self.user_texts):
            raise Reject("QUOTE_NOT_FOUND", "quote 가 사용자 메시지에 그대로 없습니다. 사용자가 한 말을 그대로 인용하세요.")

    def _propose(self, card: dict, qids: set[str] | frozenset[str] = frozenset(),
                 merchants: set[tuple[str, str]] | frozenset[tuple[str, str]] = frozenset(),
                 touched_merchant: tuple[str, str] | None = None) -> dict:
        # 같은 질문이 두 카드에 담기면 사용자가 같은 답을 두 번 누르게 된다. 카드 한 장에 다 담고 다른 카드를 또 만드는 일이 있었다.
        # propose_answer 끼리는 질문 id 로, propose_answers 와 비소명 대기 propose_answer 는 (질문 종류, 가맹점)으로 겹침을 본다.
        if (qids & self.proposed_q) or (touched_merchant and touched_merchant in self.proposed_m) or (
            merchants & (self.proposed_m | self.proposed_q_m)
        ):
            raise Reject("ALREADY_PROPOSED", "이 질문은 이번 답에서 이미 카드에 담았습니다. 다시 만들지 않습니다.")
        self.proposed_q |= qids
        self.proposed_m |= merchants
        if touched_merchant:
            self.proposed_q_m.add(touched_merchant)
        self.proposals.append(card)
        return {"status": "proposed", "card": card["card"]}

    def propose_answer(self, group: str, value: str, basis: str, quote: str | None) -> dict:
        g = self._get(group, "g", "질문 그룹")
        if value not in g["options"]:
            raise Reject("INVALID_OPTION", "선택지에 없는 값입니다.", allowed=g["options"])
        # 소명 대기라도 불가 추정을 확정하는 답(예: 개인)이면 다른 질문처럼 가맹점 이름으로 집어 말해도 된다
        presumed = not g["bulkAnswerable"] and value not in (g.get("confirmingValues") or [])
        if basis == "previous_answer":
            if presumed:
                raise Reject("NEEDS_USER_STATEMENT", "소명 대기 질문은 사용자가 직접 말한 사정만 근거가 됩니다.")
            if self.tier_a.get(group) != value:
                raise Reject("NO_BASIS", "이 질문은 지난번 답으로 채울 수 없습니다. "
                                         "list_questions 의 previous 가 A등급이고 충돌이 없을 때 그 값으로만 됩니다.")
        elif basis == "user_said":
            self._check_quote(quote)
            target(g["transactions"], quote, presumed)
        else:
            raise Reject("NO_BASIS", "basis 는 user_said 나 previous_answer 여야 합니다.")
        label = what(g["transactions"], g["totalAmount"])
        touched = None if presumed else (g["factType"], g["transactions"][0]["merchantNorm"])
        return self._propose({"kind": "answer", "questionIds": g["questionIds"], "value": value,
                              "source": "PREVIOUS_ANSWER" if basis == "previous_answer" else "ASSISTANT",
                              "label": label, "card": f"{label} 답변: '{shown(value)}'"},
                             qids=set(g["questionIds"]), touched_merchant=touched)

    def propose_answers(self, answers: list[dict]) -> dict:
        if not isinstance(answers, list) or not answers or not all(isinstance(a, dict) for a in answers):
            raise Reject("EMPTY", "answers 는 가맹점마다 merchant, fact_type, value, quote 를 담은 목록입니다.")
        items, keys, presumed_left = [], set(), 0
        for a in answers:
            merchant, fact_type, value, quote = a.get("merchant"), a.get("fact_type"), a.get("value"), a.get("quote")
            self._check_quote(quote)
            scope, said = scope_of(a)
            same = [r for r in self._summary(scope) if r["factType"] == fact_type and r["merchant"] == merchant]
            targets = [r for r in same if answerable(r, value)]
            if not targets:
                raise Reject("NOTHING_TO_ANSWER", f"'{merchant}' 의 '{fact_type}' 남은 질문 중 담을 것이 없습니다. "
                                                  "by_merchant 의 merchant, fact_type 을 그대로 쓰세요. "
                                                  "범위를 줬다면 그 범위에 남은 질문이 없을 수 있습니다. "
                                                  "소명 대기만 남았고 답이 confirm_values 밖이면 건마다 묻습니다.")
            if not names({"merchantNorm": merchant}, quote):
                raise Reject("AMBIGUOUS_TARGET", f"'{merchant}' 의 quote 에 그 가맹점 이름이 있어야 합니다. "
                                                 "'나머지는 전부' 같은 말은 propose_bulk_answer 로만 처리합니다.")
            if any(value not in r["options"] for r in targets):
                raise Reject("INVALID_OPTION", f"'{merchant}' 의 질문이 받지 않는 값입니다.", allowed=targets[0]["options"])
            if (fact_type, merchant, said) in keys:
                raise Reject("DUPLICATE", f"'{merchant}' 를 같은 범위로 두 번 담았습니다.")
            keys.add((fact_type, merchant, said))
            presumed_left += sum(r["groupCount"] for r in same if not answerable(r, value))
            count, amount = sum(r["questionCount"] for r in targets), sum(r["totalAmount"] for r in targets)
            weekend = self._weekend_part(scope, lambda r, f=fact_type, m=merchant, v=value:
                                         r["factType"] == f and r["merchant"] == m and answerable(r, v))
            label = " ".join(x for x in (merchant[:20], said, f"{count}건 {amount:,}원") if x)
            if 0 < weekend < count:
                label += f"(주말 {weekend}건 포함)"
            # 질문 id 대신 조건을 담는다. 적용할 때 서버가 그 가맹점의 남은 그룹을 한 번에 답한다(api.md 3.11 merchants, scope)
            items.append({"label": label, "value": value, "source": "ASSISTANT", "factType": fact_type,
                          "merchant": merchant, **({"scope": scope} if scope else {})})
        out = self._propose(answers_card(items, self.batch), merchants={(f, m) for f, m, _ in keys})
        if presumed_left:
            out["presumed_left"] = presumed_left  # 소명 대기라 담지 않은 그룹 수(불가를 푸는 답). 건마다 날짜나 금액을 들어 묻는다
        return out

    def propose_bulk_answer(self, fact_type: str, value: str, quote: str, days=None, date_from=None, date_to=None,
                            min_amount=None, max_amount=None) -> dict:
        self._check_quote(quote)
        scope, said = scope_of({"days": days, "date_from": date_from, "date_to": date_to,
                                "min_amount": min_amount, "max_amount": max_amount})
        # 남은 그룹 수로 막지 않는다. 사용자가 전부 같은 답이라고 말했고, 적용은 카드를 눌러야 된다
        summary = self._summary(scope)
        same = [r for r in summary if r["factType"] == fact_type]
        if not same:
            raise Reject("NOTHING_TO_ANSWER", "이 종류의 남은 질문이 없습니다.", fact_types=sorted({r["factType"] for r in summary}))
        # 소명 대기는 불가를 푸는 답이면 서버도 빼고 답한다(api.md 3.11). 카드의 건수도 같게 센다
        targets = [r for r in same if answerable(r, value)]
        if not targets:
            raise Reject("PRESUMED_ONLY", "이 종류의 남은 질문은 소명 대기뿐이라 이 답으로는 한 번에 답할 수 없습니다. "
                                          "날짜나 금액으로 건마다 답하도록 안내하세요.")
        if sum(r["groupCount"] for r in targets) == 1:
            raise Reject("USE_ANSWER", "이 종류의 남은 질문은 하나입니다. list_questions 로 찾아 propose_answer 를 쓰세요.")
        common = [o for o in targets[0]["options"] if all(o in r["options"] for r in targets)]
        if value not in common:
            raise Reject("INVALID_OPTION", "이 종류의 질문 모두가 받는 선택지가 아닙니다.", allowed=common)
        count, amount = sum(r["questionCount"] for r in targets), sum(r["totalAmount"] for r in targets)
        weekend = self._weekend_part(scope, lambda r: r["factType"] == fact_type and answerable(r, value))
        part = f"(주말 {weekend}건 포함)" if 0 < weekend < count else ""
        where = f"{said} " if said else ""
        out = self._propose({"kind": "bulk_answer", "batchId": self.batch, "factType": fact_type, "value": value,
                             **({"scope": scope} if scope else {}),
                             "card": f"남은 {where}'{fact_type}' 질문 {count}건 {amount:,}원{part} 답변: '{shown(value)}'"})
        presumed_left = sum(r["groupCount"] for r in same if not answerable(r, value))
        if presumed_left:
            out["presumed_left"] = presumed_left
        return out

    def propose_classification(self, group: str, category: str, basis: str, quote: str | None) -> dict:
        g = self._get(group, "c", "분류 그룹")
        if category not in CATEGORIES:
            raise Reject("INVALID_CATEGORY", "없는 카테고리입니다.", allowed=CATEGORIES)
        if basis == "suggested_category":
            if category not in g["suggestedCategories"]:
                raise Reject("NO_BASIS", "후보 카테고리 밖입니다. 사용자가 직접 설명했을 때만 user_said 로 제안하세요.",
                             suggested=g["suggestedCategories"])
        elif basis == "user_said":
            self._check_quote(quote)
            target(g["transactions"], quote)
        else:
            raise Reject("NO_BASIS", "basis 는 user_said 나 suggested_category 여야 합니다.")
        return self._propose({"kind": "classification", "reviewIds": g["reviewIds"], "merchantCategory": category,
                              "card": f"{what(g['transactions'], g['totalAmount'])} 분류: {category}"})

    def propose_override(self, transaction: str, to_verdict: str, quote: str) -> dict:
        self._check_quote(quote)
        tid = self._get(transaction, "t", "거래")["id"]
        if to_verdict not in OVERRIDE_VERDICTS:
            raise Reject("INVALID_VERDICT", "판정은 가능이나 불가로만 바꿀 수 있습니다. 판단이 필요하면 세무대리인 질문을 제안하세요.",
                         allowed=OVERRIDE_VERDICTS)
        if self.be.get("/questions", transactionId=tid, status="PENDING")["items"]:
            raise Reject("USE_QUESTION", "이 거래에는 답하지 않은 질문이 있습니다. 판정을 바꾸지 말고 질문에 답하도록 "
                                         "질문 화면 이동을 제안하세요.")
        items = self.be.get("/judgments", transactionId=tid)["items"]
        if not items:
            raise Reject("NO_JUDGMENT", "이 거래는 아직 판정이 없습니다.")
        j, tx = items[0], items[0]["transaction"]
        target([tx], quote)
        if j["verdict"]["code"] == VERDICTS[to_verdict]:
            raise Reject("SAME_VERDICT", f"이미 {to_verdict} 판정입니다.")
        return self._propose({"kind": "override", "judgmentId": j["id"], "toVerdict": VERDICTS[to_verdict],
                              "reason": quote.strip(),
                              "card": f"{what([tx], tx['amount'])} 판정을 {j['verdict']['label']}에서 "
                                      f"{to_verdict}{'으로' if to_verdict == '가능' else '로'} 변경"})

    def add_handoff_note(self, text: str, transactions: list[str] | None, quote: str) -> dict:
        self._check_quote(quote)
        text = (text or "").strip()
        if not text or len(text) > NOTE_CHARS:
            raise Reject("BAD_TEXT", f"질문은 1~{NOTE_CHARS}자로 쓰세요.")
        # 카드 문구는 답 본문의 검증을 거치지 않고 그대로 세무대리인에게 간다. 숫자와 조문을 여기서 본다.
        # 조문은 판정에서 받은 것에 더해 사용자가 직접 말한 것도 물을 수 있다.
        reasons = fact_problems(text, self.sources, self.citations + self.user_texts)
        if reasons:
            raise Reject("UNVERIFIED_TEXT", " ".join(reasons))
        ids = [self._get(r, "t", "거래")["id"] for r in transactions or []]
        return self._propose({"kind": "handoff_note", "text": text, "transactionIds": ids,
                              "card": f"세무대리인 질문 추가: {text}"})

    def memory(self, op: str, memory: str | None, fact: str | None, quote: str) -> dict:
        """기억 작업을 쌓기만 한다. 저장은 백엔드가 같은 검사를 다시 하고 한다(UserMemoryService.apply)."""
        if len(self.memory_ops) >= 5:
            raise Reject("TOO_MANY", "한 턴에 기억 작업은 5개까지입니다.")
        if op == "add":
            if problem := fact_problem(fact, quote, self.message):
                raise Reject(problem, MEMORY_REJECTED[problem])
            fact = fact.strip()
            if fact in self.facts.values():
                raise Reject("DUPLICATE", "이미 같은 기억이 있습니다.")
            if len(self.facts) >= MAX_MEMORIES or sum(map(len, self.facts.values())) + len(fact) > TOTAL_FACT_CHARS:
                raise Reject("MEMORY_FULL", "기억이 가득 찼습니다. 비슷한 기억을 update 로 합치거나 오래된 것을 지워도 되는지 사용자에게 묻습니다.",
                             memories=self.facts)
            self.facts[f"new{len(self.memory_ops) + 1}"] = fact
            self.memory_ops.append({"op": "ADD", "id": None, "fact": fact, "quote": quote.strip()})
            return {"status": "remembered"}
        if op in ("update", "delete"):
            target = self._get(memory, "m", "기억")
            if op == "delete":
                if problem := quote_problem(quote, self.message):
                    raise Reject(problem, MEMORY_REJECTED[problem])
                self.facts.pop(memory, None)
                self.memory_ops.append({"op": "DELETE", "id": target["id"], "fact": None, "quote": quote.strip()})
                return {"status": "deleted"}
            if problem := fact_problem(fact, quote, self.message):
                raise Reject(problem, MEMORY_REJECTED[problem])
            fact = fact.strip()
            if sum(map(len, self.facts.values())) - len(self.facts.get(memory, "")) + len(fact) > TOTAL_FACT_CHARS:
                raise Reject("MEMORY_FULL", "기억이 가득 찼습니다. 더 짧게 정리하세요.")
            self.facts[memory] = fact
            self.memory_ops.append({"op": "UPDATE", "id": target["id"], "fact": fact, "quote": quote.strip()})
            return {"status": "updated"}
        raise Reject("BAD_OP", "op 는 add, update, delete 중 하나입니다.")

    def propose_navigation(self, route: str) -> dict:
        if route not in ROUTES:
            raise Reject("INVALID_ROUTE", "없는 화면입니다.", allowed=list(ROUTES))
        return self._propose({"kind": "navigation", "route": route, "card": f"{ROUTES[route]} 화면으로 이동"})
