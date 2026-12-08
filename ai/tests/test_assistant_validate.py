"""비서 최종 답 검증."""

import time

import pytest

from assistant.validate import problems

SOURCES = ['{"count": 5, "sum": 40800, "items": [{"date": "2026-09-12(토)", "amount": 12800}]}', "9월에 카페에서 얼마 썼어?"]
CITATIONS = ["소득세법 제33조 제1항 제5호"]


def test_도구_결과의_숫자와_조문만_쓴_답은_통과한다():
    answer = "9월 카페 결제는 5건, 합계 40,800원입니다. 근거는 소득세법 제33조입니다. 2026년 9월 12일 결제가 가장 큽니다."
    assert problems(answer, SOURCES, CITATIONS) == []


@pytest.mark.parametrize(("answer", "reason"), [
    ("합계 45,000원입니다.", "숫자 45,000"),
    ("관리비는 50% 정도로 하시면 됩니다.", "숫자 50"),
    ("소득세법 제27조에 따라 가능합니다.", "제27조"),
    ("확인했습니다!", "느낌표"),
    ("**합계**는 40,800원입니다.", "마크다운"),
    ("남은 질문은\n- 통신\n- 구독입니다.", "마크다운"),
    ("합계는 40,800원이에요.", "'-요'체"),
    ("g1 질문에 답하면 됩니다.", "내부 별칭"),
    ("AI 추천 답을 넣었습니다.", "'AI 추천'"),
])
def test_반려_사유를_돌려준다(answer, reason):
    assert any(reason in p for p in problems(answer, SOURCES, CITATIONS))


def test_조_원은_조문으로_보지_않는다():
    assert not any("조문" in p for p in problems("국가 예산은 12조 원입니다.", ["12"], []))


# SOURCES 의 합계는 40,800 이다
@pytest.mark.parametrize("answer", ["합계는 사만 원입니다.", "합계는 4만 원입니다.", "합계는 4만원입니다."])
def test_도구_결과에_없는_한글_금액은_반려한다(answer):
    assert any("40,000" in p for p in problems(answer, SOURCES, CITATIONS))


@pytest.mark.parametrize("answer", ["합계는 4.08만 원입니다.", "합계는 4만 8백원입니다.", "합계는 사만 팔백 원입니다."])
def test_도구_결과와_같은_한글_금액은_통과한다(answer):
    assert problems(answer, SOURCES, CITATIONS) == []


def test_삼십만_원처럼_쓴_한글_금액을_잡는다():
    assert any("300,000" in p for p in problems("한도는 삼십만 원입니다.", SOURCES, CITATIONS))
    assert problems("한도는 삼십만 원입니다.", ['{"limit": 300000}'], []) == []
    assert problems("1억 2천만 원입니다.", ['{"total": 120000000}'], []) == []


def test_사용자가_한글로_쓴_금액은_숫자로_답해도_된다():
    assert problems("30만 원 결제를 찾았습니다. 금액은 300,000원입니다.", ["30만원짜리 결제 찾아 줘"], []) == []


def test_금액이_아닌_한글은_숫자로_보지_않는다():
    assert problems("만약 이 원칙이 맞다면 질문에 답해 주십시오.", SOURCES, CITATIONS) == []


def test_긴_숫자가_있어도_금방_끝난다():
    # 금액 정규식이 숫자 덩어리를 여러 갈래로 나눠 보면 길이에 지수적으로 느려진다(사용자가 긴 숫자를 붙여 넣는 경우)
    start = time.monotonic()
    problems("안내드리겠습니다.", ["0" * 5000, "1 2 3 4 5 6 7 8 9 " * 300], [])
    assert time.monotonic() - start < 1
