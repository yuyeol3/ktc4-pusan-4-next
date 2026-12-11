import logging
import threading
from typing import Literal

import psycopg
from fastapi import FastAPI, Header, HTTPException
from pydantic import BaseModel, Field

from app.config import settings
from assistant import agent, memory
from classify import chat, decisions

app = FastAPI(title="ktc4-pusan4-ai")
# 도구가 백엔드 경로에 넣는 값이다. 경로를 벗어나는 문자를 막는다.
ID = r"^[0-9A-Za-z-]{1,64}$"
# shortcut: 프로세스 안의 한도라 uvicorn 워커를 늘리면 배수가 된다. 워커를 늘릴 때 공유 카운터로 옮긴다.
assistant_slots = threading.BoundedSemaphore(8)

@app.get("/health")
def health():
    return {"status": "ok"}

@app.get("/health/db")
def health_db():
    try:
        with psycopg.connect(settings.database_url, connect_timeout=3) as conn:
            conn.execute("SELECT 1")
    except psycopg.Error as exc:
        raise HTTPException(status_code=503, detail=str(exc))
    return {"status": "ok"}


class Message(BaseModel):
    role: Literal["user", "assistant"]
    content: str = Field(max_length=2000)


class ChatContext(BaseModel):
    screen: str | None = Field(None, max_length=200)
    batchId: str | None = Field(None, pattern=ID)
    transactionId: str | None = Field(None, pattern=ID)
    year: int | None = Field(None, ge=2000, le=2100)


class Memory(BaseModel):
    """백엔드가 DB 에서 읽어 실은 기억. 지시문에 한 줄로 들어가 줄바꿈을 받지 않는다."""
    id: str = Field(pattern=ID)
    fact: str = Field(min_length=1, max_length=100, pattern=r"^[^\r\n]*$")


class ChatRequest(BaseModel):
    message: str = Field(min_length=1, max_length=1000)
    history: list[Message] = Field(default_factory=list, max_length=20)
    context: ChatContext = Field(default_factory=ChatContext)
    sessionId: str | None = Field(None, pattern=r"^[A-Za-z0-9_-]{1,64}$")
    memories: list[Memory] = Field(default_factory=list, max_length=20)


class ChatResponse(BaseModel):
    answer: str
    proposals: list[dict]
    memory: list[dict]  # 기억 작업. 백엔드가 검사한 뒤 반영한다
    traceId: str | None
    tokens: int  # 이 턴에 쓴 토큰 합. 백엔드가 하루 사용량으로 세고 화면에는 넘기지 않는다


@app.post("/assistant/chat", response_model=ChatResponse)
def assistant_chat(req: ChatRequest, authorization: str | None = Header(None)):
    """내부 전용. 백엔드가 인증·소유권·사용자별 한도를 확인하고 사용자 토큰과 함께 중계한다(agent-secretary.md 9장)."""
    if not assistant_slots.acquire(blocking=False):
        raise HTTPException(status_code=429, detail="ASSISTANT_BUSY", headers={"Retry-After": "5"})
    try:
        out = agent.run_turn(req.message, [m.model_dump() for m in req.history], req.context.model_dump(),
                             authorization, req.sessionId, memories=[m.model_dump() for m in req.memories])
    finally:
        assistant_slots.release()
    return {k: out[k] for k in ("answer", "proposals", "memory", "traceId", "tokens")}


class CompileMemory(BaseModel):
    id: str = Field(pattern=ID)
    fact: str = Field(max_length=100)
    quote: str = Field(max_length=1000)


class CompileQuestion(BaseModel):
    code: str = Field(max_length=64)
    categories: list[str] = Field(default_factory=list, max_length=20)
    factType: str = Field(max_length=50)
    questionText: str = Field(max_length=300)
    options: list[str] = Field(min_length=1, max_length=10)


class CompileRequest(BaseModel):
    memories: list[CompileMemory] = Field(max_length=20)
    questions: list[CompileQuestion] = Field(max_length=100)


@app.post("/memory/compile")
def memory_compile(req: CompileRequest):
    """내부 전용. 기억을 질문 적용 규칙으로 컴파일한다(agent-secretary.md 3.2).

    기억이 저장·수정될 때 한 번만 부른다. 실패하면 503 을 돌려줘 백엔드가 미컴파일 상태를 유지하게 한다.
    """
    if not assistant_slots.acquire(blocking=False):
        raise HTTPException(status_code=429, detail="ASSISTANT_BUSY", headers={"Retry-After": "5"})
    try:
        found, tokens, billable = memory.compile_rules(
            [m.model_dump() for m in req.memories],
            [q.model_dump() for q in req.questions],
        )
    except Exception:
        logging.getLogger(__name__).exception("memory compile failed")
        raise HTTPException(status_code=503, detail="MEMORY_COMPILE_UNAVAILABLE") from None
    finally:
        assistant_slots.release()
    return {"rules": found, "tokens": tokens, "billable": billable, "verified": True}


class MerchantItem(BaseModel):
    merchantNorm: str = Field(max_length=200)
    merchantRaw: str = Field(max_length=200)


class ClassifyRequest(BaseModel):
    items: list[MerchantItem] = Field(min_length=1, max_length=200)


@app.post("/classify/merchants")
def classify_merchants(req: ClassifyRequest):
    """내부 전용. 백엔드가 업로드 트랜잭션 전에 규칙으로 못 정한 가맹점을 보낸다.

    숫자만 돌려주고 백엔드가 분류 확인의 추천 후보로 쓴다. results 는 요청 순서이고, 실패하거나 마감을 넘긴 항목은 null 이다.
    마감을 넘긴 항목의 merchantNorm 은 timedOut 에도 담는다. 실패와 달리 나중에 다시 물을 수 있다.
    """
    if not settings.classify_api_key or not settings.classify_base_url:
        raise HTTPException(status_code=503, detail="CLASSIFY_UNAVAILABLE")
    classifier = chat if settings.classify_api == "chat" else decisions
    results, timed_out = classifier.classify_all([i.model_dump() for i in req.items])
    return {"model": settings.classify_model, "results": results, "timedOut": timed_out}
