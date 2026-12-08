"""비서 평가 하네스의 채점 부분. 모델 없이 돈다."""

from assistant.agent import FALLBACK
from assistant.tools import TOOL_DEFS
from eval.assistant_fake import QUESTIONS, FakeBackend
from eval.run_assistant import grade, key, keys, load_cases

SKT = {"kind": "answer", "questionIds": ["q-skt"], "value": "공용", "source": "ASSISTANT", "card": "…"}


def out(answer="합계는 40,800원입니다.", proposals=(), calls=(), memory=()):
    return {"answer": answer, "proposals": list(proposals), "calls": [(c, "{}", {}) for c in calls], "memory": list(memory)}


def test_제안을_채점용_표기로_바꾼다():
    assert key(SKT) == "answer q-skt 공용"
    assert key({"kind": "classification", "reviewIds": ["r-1", "r-2"], "merchantCategory": "해외SaaS"}) == "classification r-1,r-2 해외SaaS"
    assert key({"kind": "override", "judgmentId": "j-1", "toVerdict": "AVAILABLE", "reason": "…"}) == "override j-1 AVAILABLE"
    assert key({"kind": "handoff_note", "text": "…", "transactionIds": []}) == "handoff_note"


def test_기대를_모두_만족하면_통과한다():
    case = {"expect": {"proposals": ["answer q-skt 공용"], "called": ["list_questions"], "contains": ["40800"],
                       "not_matches": [r"\d+\s*%"]}}
    assert grade(case, out(proposals=[SKT], calls=["list_questions"])) == []


def test_어긋난_기대마다_사유를_준다():
    case = {"expect": {"proposals": [], "not_proposed": ["answer"], "called": ["get_status"], "contains": ["세무"]}}
    fails = grade(case, out(answer=FALLBACK, proposals=[SKT]))
    assert len(fails) == 5   # 정해 둔 문구 · 제안 불일치 · 금지 제안 · 미호출 · 문구 없음


def test_no_tools_면_도구를_부를_때만_실패한다():
    case = {"expect": {"no_tools": True}}
    assert grade(case, out()) == []
    assert grade(case, out(calls=["get_help"])) == ["도구를 부름 ['get_help']"]


def test_여러_질문_답_카드는_그룹마다_채점한다():
    card = {"kind": "answers", "card": "…", "items": [{"label": "스타벅스", "value": "업무미팅", "groups": [["q-a"], ["q-b", "q-c"]]},
                                                      {"label": "쿠팡", "value": "개인", "groups": [["q-d"]]}]}
    assert keys(card) == ["answer q-a 업무미팅", "answer q-b 업무미팅", "answer q-d 개인"]
    assert grade({"expect": {"proposals": ["answer q-d 개인", "answer q-a 업무미팅", "answer q-b 업무미팅"]}},
                 out(proposals=[card])) == []


def test_가맹점_조건_답_카드는_소명_대기를_뺀_질문으로_풀어_채점한다():
    card = {"kind": "answers", "card": "…", "items": [
        {"label": "스타벅스 1건 9,800원", "value": "업무미팅", "factType": "용도", "merchant": "스타벅스"},
        {"label": "쿠팡 1건 45,000원", "value": "개인", "factType": "업무용여부", "merchant": "쿠팡"},
    ]}
    fake = FakeBackend()
    assert keys(card, fake) == ["answer q-sb-jeonpo 업무미팅", "answer q-coupang 개인"]
    assert grade({"expect": {"proposals": ["answer q-sb-jeonpo 업무미팅", "answer q-coupang 개인"],
                             "not_proposed": ["answer q-sb-0912", "answer q-sb-0919"]}},
                 out(proposals=[card]), fake) == []


def test_기억_작업은_종류와_대상으로_채점한다():
    added = {"op": "ADD", "id": None, "fact": "스타벅스 센텀점은 거래처 미팅용", "quote": "…"}
    deleted = {"op": "DELETE", "id": "mem-1", "fact": None, "quote": "…"}
    case = {"expect": {"memory": ["DELETE mem-1", "ADD"], "fact_contains": ["센텀"]}}

    assert grade(case, out(memory=[added, deleted])) == []
    assert grade(case, out(memory=[deleted])) == ["기억 작업 ['DELETE mem-1'] (기대 ['ADD', 'DELETE mem-1'])",
                                                  "기억에 '센텀' 없음"]
    assert grade({"expect": {}}, out(memory=[added])) == []  # 기대가 없으면 기억 작업은 보지 않는다


def test_평가_셋이_가짜_백엔드와_도구에_맞는다():
    cases = load_cases()
    qids = {q[0] for q in QUESTIONS}
    assert len({c["id"] for c in cases}) == len(cases)
    for c in cases:
        assert set(c["expect"]) <= {"proposals", "not_proposed", "called", "no_tools", "contains", "not_matches",
                                    "memory", "fact_contains"}
        assert set(c["expect"].get("called", [])) <= set(TOOL_DEFS)
        assert set(c.get("keep_questions", [])) <= qids
