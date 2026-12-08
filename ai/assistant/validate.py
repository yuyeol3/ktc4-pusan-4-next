"""비서 최종 답 검증. 걸리면 사유를 붙여 다시 쓰게 한다(pipeline/select.py 와 같은 방식).

모델이 말을 지어내도 숫자·조문·말투는 코드로 잡는다. 모델을 바꿔도 같은 기준이 유지된다.
"""

import re

NUMBER = re.compile(r"\d[\d,]*\d")  # 두 자리 이상. 한 자리(9월, 3건)는 지어내도 피해가 작고 너무 흔하다
ARTICLE = re.compile(r"(\d+)\s*조(?!\s*원)")
CASUAL = re.compile(r"(어요|아요|예요|이에요|에요|해요|돼요|네요|죠)[.?!\s]|(어요|아요|예요|에요|해요|돼요|네요)$")
ALIAS = re.compile(r"(?<![A-Za-z0-9])[gtc]\d{1,2}(?![A-Za-z0-9])")
BANNED = ["AI 추천", "AI가 판단", "AI가 판정"]
# '4만 원', '삼십만 원', '12만 8천원', '1.2만원', '1만 500원' 처럼 한글 단위나 한글 숫자로 쓴 금액. '원'으로 끝나는 것만 본다.
# 아라비아 숫자 뒤에는 단위가 바로 와야 한다(끝의 숫자 하나만 예외). 숫자끼리 붙어 이어지게 두면 긴 숫자 덩어리를
# 여러 갈래로 나눠 보느라 길이에 지수적으로 느려진다.
_UNIT_NUMBER = r"(?:\d[\d,]*(?:\.\d+)?\s?[십백천만억]|[일이삼사오육칠팔구십백천만억])"
KOREAN_AMOUNT = re.compile(rf"(?<![\w.])({_UNIT_NUMBER}(?:\s?{_UNIT_NUMBER})*(?:\s?\d[\d,]*)?)\s?원")
DIGITS = dict(zip("일이삼사오육칠팔구", range(1, 10)))
SMALL_UNITS = {"십": 10, "백": 100, "천": 1000}
BIG_UNITS = {"만": 10**4, "억": 10**8}


def korean_amounts(text: str) -> list[int]:
    """한글 단위가 들어간 금액을 원 단위 정수로 바꾼다. 아라비아 숫자만 쓴 금액은 NUMBER 가 본다."""
    out = []
    for expr in KOREAN_AMOUNT.findall(text):
        if not re.search(r"[십백천만억]", expr):
            continue
        total = section = 0
        num = None
        for t in re.findall(r"\d[\d,]*(?:\.\d+)?|.", expr.replace(" ", "")):
            if t[0].isdigit():
                num = float(t.replace(",", ""))
            elif t in DIGITS:
                num = DIGITS[t]
            elif t in SMALL_UNITS:
                section += (num if num is not None else 1) * SMALL_UNITS[t]
                num = None
            elif t in BIG_UNITS:
                total += ((section + (num or 0)) or 1) * BIG_UNITS[t]
                section, num = 0, None
        value = round(total + section + (num or 0))
        if value >= 10:  # NUMBER 와 같이 한 자리는 보지 않는다
            out.append(value)
    return out


def fact_problems(text: str, sources: list[str], citations: list[str]) -> list[str]:
    """숫자와 조문이 출처에 있는지. 최종 답과 세무대리인 질문 카드(tools.add_handoff_note)가 같이 쓴다."""
    out = []
    joined = "|".join(sources + citations)
    known = "|".join([joined.replace(",", ""), *map(str, korean_amounts(joined))])
    for n in NUMBER.findall(text):
        if n.replace(",", "") not in known:
            out.append(f"도구 결과에 없는 숫자 {n}을 썼다. 숫자는 도구 결과에 있는 값만 쓰고 직접 계산하지 않는다.")
    for value in korean_amounts(text):
        if str(value) not in known:
            out.append(f"도구 결과에 없는 금액 {value:,}원을 썼다. 숫자는 도구 결과에 있는 값만 쓰고 직접 계산하지 않는다.")
    for a in ARTICLE.findall(text):
        if not any(f"제{a}조" in c for c in citations):
            out.append(f"판정에 붙지 않은 조문 제{a}조를 썼다. 조문은 get_judgment 로 받은 것만 쓴다.")
    return out


def problems(answer: str, sources: list[str], citations: list[str]) -> list[str]:
    """반려 사유 목록. 비어 있으면 통과다.

    sources: 이 턴의 도구 결과, 사용자 메시지, 화면 맥락. citations: 이 턴에 get_judgment 로 받은 조문 제목.
    """
    out = fact_problems(answer, sources, citations)
    if "!" in answer:
        out.append("느낌표를 썼다.")
    if "**" in answer or re.search(r"(?m)^\s*(#|[-*•]\s|\d+\.\s)", answer):
        out.append("마크다운(굵게, 목록 기호, 제목)을 썼다. 평범한 문장으로 쓴다.")
    if CASUAL.search(answer):
        out.append("'-요'체를 썼다. '-합니다'체로 쓴다.")
    if ALIAS.search(answer):
        out.append("g1, t3 같은 내부 별칭을 썼다. 가맹점·날짜·금액으로 말한다.")
    out += [f"'{b}'라는 표현은 쓰지 않는다." for b in BANNED if b in answer]
    return out
