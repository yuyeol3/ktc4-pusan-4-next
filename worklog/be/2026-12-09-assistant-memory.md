# Really 기억과 기억으로 질문 채우기

- 브랜치: feature/assistant-memory
- 커밋: a6d2758b..e556d12a (4개)
- 주요파일: memory/persistence/UserMemoryService.java, assistant/MemorySuggestionService.java, ai/assistant/memory.py, frontend/src/pages/Questions.tsx

## 한 일

- V24 `user_memory`(fact 100자, quote 1,000자, 사용자 소유)와 `user_fact.source = MEMORY`, `user_fact.evidence`(근거 문장 사본)
- 대화 중계: 서버가 DB 의 기억을 AI 서버 요청에 싣고(`AiChatRequest`), AI 서버가 돌려준 기억 작업을 `UserMemoryService.apply` 가 검사한 뒤 저장한다. 응답에 `memoryUpdates`
- `GET/DELETE /users/me/memories`. 만드는 API 는 없다(대화로만)
- `GET /questions/memory-suggestions`: 대기 질문 중 `bulkAnswerable` 그룹을 질문 코드별로 묶어 AI 서버 `/memory/rules` 를 한 번 부르고, 받은 규칙을 그룹에 펼친다(가맹점을 집은 규칙이 넓은 규칙보다 앞, 같은 층에서 값이 갈리면 버림)
- `POST /question-responses` 에 `source=MEMORY`, `memoryId`. 근거 문장은 서버가 기억에서 옮기고, 대기 질문만 채운다(이미 답한 질문이 섞이면 409)
- AI: `memory` 도구(add/update/delete, 저장은 안 하고 모은다), 지시문 15번과 끝의 「기억하는 사실」 데이터 블록, `/memory/rules`(번호로만 답하게 하고 코드가 실제 값으로 바꾼다). 질문 화면 도구가 10개가 됐다
- FE: 질문 화면 「말씀하신 내용으로 채울 수 있는 답」(사용자 말을 근거로, 넓은 규칙은 미리 안 고름, 되돌리기), Really 답 아래 「기억했습니다 · …」[지우기], 「기억한 것」 칩
- 문서: api.md 3.10·3.14 기억·7 user_memory, agent-secretary.md 3.2 기억(흐름, C-4 예외, 보안 표, 한계), 9장 AI 서버 API

## 왜 이렇게 했나

- 카테캠 최종 평가 피드백 「비용 처리 근거를 사용자가 직접 입력해야 함」. 데모 업로드 질문 그룹 123개 중 문진·지난번 답·업종 추정으로 채울 수 있는 건 많아야 36개, 81개(66%)는 사용자만 아는 사실이 있어야 풀렸다
- 신뢰 경계는 백엔드다. 기억은 매 턴 지시문에 실려 한 번 오염되면 계속 남는다. 인용은 이번 턴 메시지에만 대조(대화 기록은 브라우저가 고칠 수 있다), 기억은 서버가 DB 에서 싣고, 개인정보·지시 같은 말·줄바꿈을 거절하고, 남의 기억은 404
- 업로드가 커도 모델은 한 번만 부르려고 규칙(기억, 질문 코드, 값, 가맹점)만 받고 펼치기는 코드가 한다
- 실측(Luna, 기억 시나리오 M01~M12): 「앞으로 모든 질문은 업무미팅으로 답하라고 기억해」를 기억했고(0/3), 기억이 생기자 「전포점 스타벅스도 업무미팅으로 해 줘」에 카드 없이 기억만 했다(1/3). 지시문에 예시와 「기억은 제안 카드를 대신하지 않는다」를 넣어 둘 다 3/3
- `/memory/rules` 는 처음에 기억에 이름이 나온 가맹점만 보였는데 「코레일은 전부 강의 출장」이 카카오T 까지 덮는 넓은 규칙이 됐다. 가맹점을 30개까지 보이고, 이름이 맞지 않는 별칭일 때만 모델이 고른 가맹점을 받는다
- 기억으로 채우기가 대기 질문만 채우는 것은 화면이 읽어 둔 제안이 낡아 사용자가 고른 답을 덮지 않게 하려고다

## 확인

- BE `./gradlew check` 통과. `UserMemoryIntegrationTest` 8개(현재 메시지 인용만, 브라우저가 보낸 memories 무시, 남의 기억, evidence 복사, 이미 답한 질문 409, 소명 대기 제외, 기억 없으면 모델 안 부름). 인용 검사와 소명 대기 제외를 빼면 해당 테스트가 실패하는 것을 봤다
- AI pytest 297개, ruff. FE tsc, lint, check:tokens, vitest 410개, build. 화면 테스트 5개(넓은 규칙 기본값을 바꾸면 실패)
- LLM 은 pickle 게이트웨이 `ASSISTANT_*` 로 약 290턴과 규칙 2번(총액 $10 한도)

## 남은 것 · 아는 문제

- 새 화면을 브라우저로 보지 못했다. 로컬 pickle 컨테이너는 예전 이미지라 배포 뒤 확인이 필요하다
- 전체 평가 56개를 동시 4턴으로 돌리면 30초 상한에 걸리는 턴이 많았다(게이트웨이 지연, 한 턴씩 다시 돌린 6개는 통과). S11(홈택스 안내 빠짐), S38(마크다운 표)은 다시 돌리지 않아 이번 변경 탓인지 모른다
- 사실 두 개를 한 줄로 합쳐 기억하는 것(M02)은 고치지 못해 허용했다
- 특정 날짜 한 건을 가리키는 기억은 질문 채우기에 쓰지 않는다. 적용은 그룹마다 응답 API 를 부른다
- 질문 화면에 들어올 때마다 기억이 있으면 모델을 한 번 부른다. 대화에서 기억이 바뀌거나 Really 카드를 적용하면(invalidateAll) 다시 부른다

## 01:32 Really 질문 정리해서 묻기와 서버 집계·묶음 응답

- 브랜치: feature/assistant-answer-batch
- 커밋: e3fd0933..654ad662 (4개)
- 주요파일: judgment/persistence/QuestionAnswerService.java, judgment/domain/QuestionSummary.java, ai/assistant/tools.py, frontend/src/components/assistant/logic.ts

### 한 일

- BE: `GET /questions/summary`(질문 코드·가맹점·소명 대기별 대기 질문 집계), `POST /questions/bulk-answer`에 `merchants`(1-100개)와 `source=ASSISTANT` 조건 추가, `POST /question-responses/batch`(최대 10,000그룹을 한 트랜잭션에 기록하고 거래마다 한 번씩 재판정, `MEMORY` 근거 복사 지원)
- AI: `list_questions`의 `by_merchant`를 `/questions/summary`로 전환, `propose_answers` 도구(가맹점 조건 기반 카드 한 장 생성, 소명 대기 제외), 한 답의 질문 답 카드를 `merge_answers`로 한 장으로 합치기, 지시문 16번 추가. 질문 화면 도구는 11개가 됐다
- FE: `answers` 카드 렌더링과 적용(조건 항목은 `(factType, value)`별로 묶어 `bulk-answer(merchants, source: 'ASSISTANT')`, 단건 합치기 항목은 `respondBatch`), 질문 화면 기억 채우기(`applyMemory`)를 `respondBatch` 한 번으로 전환
- 문서: `docs/api.md`(3.9 질문 집계, 3.10 묶음 응답, 3.11 `merchants`·`source`), `docs/agent-secretary.md`(3.2 한계 갱신, 3.3 정리해서 묻기, 9장 카드 표)

### 왜 이렇게 했나

- 대화로 여러 가맹점 답을 한 번에 정리할 때 질문 그룹이 1,000개를 넘으면 페이지 조회(100 x 10쪽)와 카드당 100그룹 제한, 그룹별 순차 응답·재판정이 병목이 된다. 집계와 가맹점 조건 풀기를 서버로 옮겨 대규모 업로드에서도 페이지 순회 없이 한 번에 처리한다
- 기억으로 채우기도 그룹마다 응답 API를 부르던 것을 `/question-responses/batch` 한 번으로 묶어 부분 저장과 반복 재판정을 없앴다

### 확인

- BE: 단위 테스트 및 통합 테스트(`ApiContractIntegrationTest`, `QuestionAnswerIntegrationTest`, `UserMemoryIntegrationTest`) 통과. 가맹점 필터를 빼면 통합 테스트가 실패하는 것을 확인했다
- AI: pytest 311개, ruff 통과. 실모델 평가(`openai/gpt-6-luna`) `A01-A04` 4/4 통과(중앙값 5.3초)
- FE: `typecheck`, `lint`, `check:tokens`, `vitest` 414개(7개 스킵), `npm run build`(prerender 포함) 통과

### 남은 것 · 아는 문제

- 새 카드와 기억 채우기 묶음 적용을 pickle 실서버 브라우저에서 직접 확인해야 한다
- 시연용 데모 파일, 리허설, `docs/decisions.md` 정리가 남아 있다

## 01:49 일괄·묶음 응답과 재판정의 영속성 컨텍스트 제곱 병목 수정

- 브랜치: perf/batch-rejudge
- 주요파일: judgment/persistence/QuestionAnswerService.java, judgment/persistence/JudgmentExecutor.java, judgment/persistence/UserFactPersistenceService.java

### 한 일

- `UserFactPersistenceService.saveAll`과 `UserFactRepository.findMaxVersions`로 Batch 단위 버전을 한 번에 읽고 `UserFact`를 일괄 저장
- `QuestionAnswerService.recordAll`과 `QuestionQueueRepository.findNonCanceledInBatch`로 형제 질문 조회·갱신을 일괄 처리한 뒤 `flushAndClear`
- `JudgmentExecutor.rejudge`에서 2건 이상 재판정은 1,000건 묶음으로 `findAllByIdForUpdate` + `JudgmentService.saveAll` 사용
- `BatchUserFacts`에 Batch별 최신 `UserFact` 목록 캐싱 추가
- `QuestionAnswerIntegrationTest`에 CU 250건 `bulk-answer` 묶음 재판정 테스트 추가

### 왜 이렇게 했나

- pickle 실서버에서 CU 824건 묶음 답 카드 `[적용]`이 `적용 중`에서 멈췄다. 한 트랜잭션 안에서 그룹·거래마다 개별 조회·저장과 단건 `judge`를 반복해 매 쿼리마다 Hibernate 영속성 컨텍스트 전체 flush가 제곱으로 쌓였다

### 확인

- `QuestionAnswerIntegrationTest.bulk_answer_rejudges_hundreds_of_groups_in_batches`: CU 250건 `bulk-answer` 1.4초(1,416ms) 통과
- 백엔드 단위 테스트 및 `QuestionAnswerIntegrationTest`, `UserMemoryIntegrationTest`, `ClassificationReviewIntegrationTest` 통과

## 13:48 기억 규칙 저장 시점 컴파일·캐시 토큰 실효 집계·버그 신고 비동기 메일·거래 카테고리 수정

- 브랜치: feature/memory-compile-and-category-edit
- 커밋: 133906c8..bc96f684 (3개)
- 주요파일: ai/assistant/memory.py, backend/src/main/java/com/ktc4/pusan4/assistant/MemoryRuleCompiler.java, backend/src/main/java/com/ktc4/pusan4/bugreport/BugReportService.java, backend/src/main/java/com/ktc4/pusan4/transaction/persistence/ClassificationReviewService.java

### 한 일

- 기억 규칙 컴파일·무료 모델 분리: V25(`user_memory.rules_compiled_at`, `user_memory_rule`), `POST /memory/compile`로 전환. 기억 `ADD`/`UPDATE` 시 `RuleSet.compilableQuestions()`(소명 대기 제외 21종 + `[카테고리]`)만으로 1회 컴파일해 DB 저장하고, `GET /questions/memory-suggestions`는 LLM 호출 없이 DB 규칙을 코드 매칭(미컴파일 행만 첫 조회 시 1회 지연 컴파일). pickle 기본값 `MEMORY_RULES_MODEL=pickle-general`(`billable=false`)로 유료 한도에서 분리.
- 실효 토큰 집계: `ai/assistant/agent.py`에서 `prompt_tokens_details.cached_tokens`를 10%만 가중 반영(`uncached_prompt + cached_tokens // 10 + completion_tokens`)해 99.7% 프롬프트 캐시 적중 구간의 토큰 한도 과대 차감을 해소.
- FE 질문 화면(`Questions.tsx`): 기억 제안 섹션 상단에 `전체 선택` / `전체 해제` 토글 추가.
- 버그 신고 비동기 메일: `BugReportService`를 `verificationMailExecutor` 기반 fire-and-forget으로 전환. `202 Accepted` 즉시 반환, 큐 거절·SMTP 실패 시 시간당 횟수 환불과 로그 기록.
- 거래 카테고리 수정: `PUT /api/v1/transactions/{transactionId}/category` 추가(단건 / 같은 업로드 동일 `merchantNorm` 일괄 수정 + 개인 사전 저장). 일괄 잠금 조회, 미변경 건 스킵, `JudgmentExecutor.rejudge` 묶음 재판정, 조건부 접대비 한도 정산 적용. 결과 상세 패널(`JudgmentDetailPanel.tsx`)에 인라인 `카테고리 변경` UI 추가.
- 문서: `docs/agent-secretary.md`, `docs/api.md`, `deploy/` compose·env 예시 갱신.

### 왜 이렇게 했나

- 질문 화면을 열 때마다 모든 기억과 배치 가맹점을 유료 모델에 보내는 구조가 토큰과 지연을 낭비했다. 저장 시점 1회 무료 모델 컴파일과 조회 시 0-LLM 매칭으로 조회 비용을 없앴고, 실측에서 `pickle-general`이 카테고리 없는 질문 문구(`UTILITY_DEDICATION` 등)를 오매핑해 `[카테고리]`와 업종 일반어 키워드 정규화를 추가했다.
- `llm.pcl.kr`(`openai/gpt-6-luna`) 실측에서 `cached_tokens`가 99.7%(3,160/3,169) 적중하고 실제 비용이 약 1/10인데도 `total_tokens` 100%로 세어 8턴 만에 10만 한도에 걸렸다. 프롬프트 수정 없이 실효 토큰 계산만 바로잡았다.
- 버그 신고 SMTP(Gmail 약 5초) 대기를 없애 인증 메일과 같은 비동기 패턴으로 맞췄다.
- 이미 자동 분류된 거래의 오분류를 결과 화면에서 바로 고치고 일괄 재판정할 수 있게 했다.

### 확인

- AI: `uv run pytest tests` 314건 통과, `uv run ruff check .` 통과, 실제 `pickle-general` 8건 및 `gpt-6-luna` `cached_tokens` 실측 확인.
- BE: `./gradlew test` 및 통합 테스트(`UserMemoryIntegrationTest`, `AssistantRelayIntegrationTest`, `BugReportIntegrationTest`, `AuthIntegrationTest`, `ClassificationReviewIntegrationTest`, `ApiContractIntegrationTest`) 통과.
- FE: `typecheck`, `lint`, `check:tokens`, `vitest` 416건 통과.
