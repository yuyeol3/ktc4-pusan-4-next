# 대량 질문 응답·재판정·한도 정산 병목 제거

- 브랜치: perf/batch-answer-bottlenecks
- 커밋: c51be8c9 (1개)
- 주요파일: UserFactEntity.java, LimitBucketPersistenceService.java, UserFactIndex.java, QuestionAnswerService.java

## 한 일

- `UserFactEntity` 가 `AssignedIdEntity<UUID>` 를 상속해 `saveAll` 시 행마다 발생하던 `SELECT ... WHERE id = ?` 사전 조회를 없애고 `reWriteBatchedInserts` 배치 INSERT 가 적용되게 했다.
- `LimitBucketPersistenceService.replaceProvisional` 을 범위 일괄 삭제(`deleteScope`)와 1,000건 청크 native multi-row `INSERT`(`LimitBucketEntryRepositoryCustomImpl.insertProvisional`)로 바꿔 `IDENTITY` PK 로 인한 행별 `INSERT` 왕복을 없앴다. 중복 `judgmentId` 검증은 그대로 유지한다.
- `UserFactIndex` 를 추가해 `JudgmentEngine.answerOf` 가 `(scopeKey, factType)` 키로 O(1) 조회하게 했다. `BatchUserFacts` 가 배치별 인덱스를 캐싱해 `JudgmentExecutor` 가 재판정·실행 시 재사용한다.
- `QuestionAnswerService.recordAll` 이 `QuestionQueueEntity` 전체를 영속성 컨텍스트에 올리고 dirty checking 으로 행별 `UPDATE` 하던 경로를 최소 투영 조회(`findNonCanceledRefsInBatch`, `SiblingRef`)와 1,000건 청크 native `UPDATE question_queue ... FROM (values ...)`(`recordAnswers`)로 바꿨다.
- 단위 테스트(`JudgmentEngineTest.user_fact_index_matches_list_behavior_including_invalid_first_fact`)와 통합 테스트(`QuestionAnswerIntegrationTest.batch_answer_with_memory_rejudges_hundreds_of_groups_and_settles_limits_in_batches`)를 추가했다.

## 왜 이렇게 했나

- 기억 채우기·일괄 응답으로 수천 건의 거래 단위 질문(예: 카페·편의점 수천 건)을 `POST /question-responses/batch` 로 한 번에 적용할 때 2에서 5초가 걸렸다.
- 질문 응답과 판정을 수동으로 분리하면 연쇄 질문 자동 취소(불가 확정 시 뒤 질문 정리)가 깨지고 결과·요약·비서 조회마다 미반영 상태를 다뤄야 해서, 먼저 동기 경로의 DB 왕복·선형 탐색 병목을 제거하는 쪽을 택했다.

## 확인

- 단위 테스트(`.\backend\gradlew.bat -p backend test`): 503건 중 502건 통과, 1건 기존 스킵 (`JudgmentEngineTest` 신규 테스트 포함)
- 관련 통합 테스트 5개 스위트(99건) 전체 통과: `QuestionAnswerIntegrationTest`(35), `LimitSettlementIntegrationTest`(13), `JudgmentSchemaIntegrationTest`(36), `JudgmentReferencesIntegrationTest`(4), `UserMemoryIntegrationTest`(11)
  - CU 250건 `bulk-answer` (`bulk_answer_rejudges_hundreds_of_groups_in_batches`): 0.743초(셋업 포함)
  - 카페 300건+편의점 300건 `batch`+접대비 300행 한도 정산 (`batch_answer_with_memory_rejudges_hundreds_of_groups_and_settles_limits_in_batches`): 1.799초(셋업·검증 포함)
- 전체 `integrationTest` 353건 중 352건 통과, 1건 스킵(`JUDGMENT_BENCH=1` 전용). `AuthIntegrationTest.password_reset_logs_out_everywhere_and_only_new_password_works` 1건이 전체 실행 중 400으로 실패했으나 `AuthIntegrationTest` 단독 재실행(35건)에서는 통과했다.
- `pmdMain`: 신규/수정 파일 위반 0건

## 남은 것 · 아는 문제

- 운영 VM 에서 실제 3,600여 건 이상 묶음 적용 체감 시간을 확인해야 한다. 수만 건 단위에서 동기 응답이 다시 부담되면 대량 적용만 백그라운드 비동기 재판정으로 분리하는 확장을 검토한다.
- 기억 적용 직후의 `undoMemory`(되돌리기)는 여전히 그룹마다 순차 `withdraw` 를 부르고 있어 필요 시 배치 `withdraw` 로 묶을 수 있다.

## 16:02 묶음 답 취소 API 추가 및 대량 판정·답변 JDBC 배치 전환

- 브랜치: perf/batch-withdraw-and-jdbc-bulk
- 커밋: d74b9d55 (1개)
- 주요파일: QuestionAnswerService.java, JudgmentService.java, UserFactPersistenceService.java, frontend/src/pages/Questions.tsx

### 한 일

- BE `POST /api/v1/question-responses/withdraw/batch` (`BatchWithdrawRequest`, `QuestionController.withdrawAll`, `QuestionAnswerService.withdrawAll`, `UserFactPersistenceService.withdrawAll`, `QuestionQueueRepositoryCustomImpl.withdrawAnswers`) 를 추가해 여러 질문 그룹의 답을 한 트랜잭션에서 취소하고 한 번씩만 재판정하게 했다.
- `UserFactRepositoryCustomImpl.insertAll`, `JudgmentRepositoryCustomImpl.insertAll`·`insertInputFacts`, `QuestionQueueRepositoryCustomImpl.insertPendingAll` 을 추가해 `UserFactPersistenceService.saveAll` 과 `JudgmentService.saveAll` 의 Hibernate 엔티티·컬렉션 배치 대신 `JdbcTemplate.batchUpdate(..., 500)` + JSON 직렬화 캐시로 처리하도록 바꿨다.
- `QuestionAnswerService.answerAll` 검증 조회를 `QuestionQueueEntity` 전체 대신 최소 투영(`findAnswerTargetRefs`)으로 바꿨다.
- FE `withdrawBatch` 계약·클라이언트·목업을 추가하고, `Questions.tsx` 의 `undoMemory` 를 순차 `withdraw` 루프 대신 `withdrawBatch` 1회 호출 + `memoryQ.reload()` 로 전환했으며, `applyMemory`·`undoMemory` 의 `setSettling(true)`(0.6초 추가 잠금)를 제거했다.
- 문서(`docs/api.md` 3.10 묶음 답 취소), 계약 테스트(`ApiContractIntegrationTest`, `ApiResponseContractTest`), 통합 테스트(`QuestionAnswerIntegrationTest` 600건 적용+600건 묶음 취소, 검증 실패 롤백·멱등), FE 테스트(`Questions.memory.test.tsx`)를 갱신·추가했다.

### 왜 이렇게 했나

- 1만 건 업로드 기준 4,000건 이상을 기억으로 한 번에 채울 때 Hibernate 엔티티·`@ElementCollection` 생성 비용과 `undoMemory` 의 그룹별 순차 `withdraw` HTTP 루프가 병목이 됐다.
- 비동기 재판정 분리는 적용 직후 되돌리기 레이스 컨디션, 재판정 전 옛 `questionId` 409, 연쇄 질문 취소 지연, 결과·내보내기·비서 조회 불일치, 반쪽 커밋 위험이 커서, 기존 트랜잭션 원자성과 API 계약을 유지한 채 동기 경로를 JDBC 배치 + 배치 취소 API로 최적화하는 방향을 택했다.

### 확인

- FE: `typecheck`, `lint`, `check:tokens`, `vitest` (`46 passed | 1 skipped (47)` 파일, `416 passed (423)` 테스트) 통과
- BE 단위·정적 검사(최종 수정 후): `.\backend\gradlew.bat -p backend test` 504건 중 503건 통과(1건 기존 스킵), `pmdMain` 신규 메서드 복잡도 위반 0건
- BE 통합 테스트: 6개 스위트(`QuestionAnswerIntegrationTest` 36, `LimitSettlementIntegrationTest` 13, `JudgmentSchemaIntegrationTest` 36, `JudgmentRunIntegrationTest` 7, `UserMemoryIntegrationTest` 11, `ApiContractIntegrationTest` 2) 105건 모두 통과. 최종 수정 후 `QuestionAnswerIntegrationTest`(36건, 7.978초; 600건 적용 + 600건 묶음 취소 + 셋업·검증 합산 1.987초, CU 250건 `bulk-answer` 0.707초) 및 `JudgmentRunIntegrationTest`(7건, 2.12초) 재통과 확인.

### 남은 것 · 아는 문제

- 운영 VM(1 vCPU) 에서 4,000건 이상 적용·되돌리기 실제 체감 시간을 배포 후 확인해야 한다.

## 22:31 비서 대화 기록 HMAC 서명

- 브랜치: feature/assistant-history-signature
- 커밋: c896e28d (1개)
- 주요파일: assistant/HistorySignature.java, assistant/AssistantRelayService.java, frontend/src/components/assistant/logic.ts

### 한 일

- 백엔드가 답마다 (사용자, `sessionId`, 그 턴의 사용자 말, 답 앞 2,000자)에 HMAC-SHA256 서명을 붙여 `ChatResponse.sig`로 돌려준다
- 다음 턴 `history`가 (사용자 말, 서명이 맞는 답) 쌍으로만 되어 있을 때만 AI 서버로 넘긴다. 아니면 오류 없이 기록을 빼고 `message`만 보낸다. `sig`는 AI 서버로 넘기지 않는다(`AiChatRequest.Message`)
- 키는 `app.auth.jwt-secret`에서 용도("assistant-history")를 나눠 만든다. 비면 기동마다 새 키다
- FE: 답 항목에 `sig`를 보관하고 `historyOf`/`trimHistory`가 그대로 싣는다
- 문서: api.md 3.14 요청·응답, agent-secretary.md 3.2 보안 표와 9장 `history`

### 왜 이렇게 했나

- 발표 한계 항목 「이력은 여전히 브라우저가 보낸다」. 기억은 이번 턴 메시지로만 인용을 대조해 막았지만, 카드 인용 검사(`_check_quote`)와 답 검증 출처는 이력 속 사용자 말을 믿었다. 지어낸 비서의 말도 프롬프트에 그대로 실렸다
- 서버 세션(Redis)은 C-12(대화를 서버에 저장하지 않는다)를 뒤집어야 해서, 저장 없이 검증할 수 있는 서명을 골랐다
- 거절(400) 대신 기록을 빼는 것은 재기동·배포로 키가 바뀐 뒤 열려 있던 대화가 막히지 않게 하려고다. 위조한 기록이 모델에 닿지 않는 것은 같다
- 화면이 기록을 2,000자로 잘라 보내므로 서버도 답을 같은 길이로 잘라 서명한다

### 확인

- BE 단위 테스트 509개, `pmdMain`·`pmdTest`·`cpdMain` 통과. `HistorySignatureTest` 5개(답·사용자 말 수정, 다른 사용자·세션, 서명 없음·깨짐, 짝 안 맞음, 다른 키, 2,000자 자른 답)
- BE 통합: `AssistantRelayIntegrationTest` 8, `UserMemoryIntegrationTest` 11, `AssistantToolScopeIntegrationTest` 22 통과. 중계에서 서명 확인을 빼면 새 테스트가 실패하는 것을 봤다
- FE `typecheck`, `lint`, `check:tokens`, vitest 418개 통과. 프로바이더에서 `sig`를 빼면 새 화면 테스트가 실패하는 것을 봤다

### 남은 것 · 아는 문제

- 같은 세션 안에서 앞쪽 문답을 빼는 것은 막지 않는다(기록은 잘라 보내야 한다)
- 배포 순간 열려 있던 대화는 서명이 없어 한 번 기록 없이 이어진다
- 브라우저에서 직접 보지 못했다. 배포 뒤 확인이 필요하다

## 23:06 Really 손발: 소명 대기 개인 일괄, 거래 집계 API, 어느 화면에서나 답하기

- 브랜치: feature/really-hands
- 커밋: 3d8899b8..bb6ef42b (3개)
- 주요파일: QuestionGroup.java, TransactionQueryRepositoryImpl.java, ai/assistant/tools.py, ai/assistant/agent.py

### 한 일

- 소명 대기 질문도 답이 불가 추정을 확정하는 값(`RuleSet.confirmingValues`, 카드 선택지 중 `verdict: 불가`)이면 일괄 답·가맹점별 답·기억 채우기에 함께 들어간다. 질문 응답에 `confirmingValues` 를 더했다
- `GET /transactions/stats`: 거래 목록 조건에 category·merchant 를 더해 전체 건수·합계, 금액 큰 거래, 가맹점·카테고리별 건수·합계를 SQL 로 준다
- AI: `analyze_transactions` 도구, `list_questions`·`propose_answers` 를 분류 확인 화면 밖 모든 화면에, 일괄 답의 남은 그룹 5개 이하 제한 삭제, 소명 대기는 확정하는 답이면 가맹점 이름만으로 담기, `remaining` 을 질문 화면과 같은 그룹 수로
- 지시문 17·18번: 할 수 없다고 하기 전에 도구 먼저, 다른 화면 일은 이동 카드, 큰 묶음부터 이어서 묻기

### 왜 이렇게 했나

- Really 를 직접 써 보니 금액 순위를 못 냈고(목록 1,000건 페이지만 있음), 결과 화면에서 질문 화면으로 말로만 돌려보냈고, 주말 김밥천국 159건처럼 「개인」으로 확정만 하면 되는 소명 대기를 건마다 물었다. 남은 질문 수도 화면(그룹 수)과 Really(질문 수)가 달랐다(4,041 vs 4,052)
- 프로젝트가 끝나 C-5(소명 대기 건별)·일괄 답 5개 이하 같은 팀 제약은 사용자 편의 쪽으로 푼다는 결정(사용자, 2026-12-10). 다만 불가를 푸는 답은 여전히 건마다 받는다. 판정이 바뀌는 쪽만 근거를 좁게 둔다
- LLM 에 판정·적용을 넘기지 않았다. 부족한 건 판단이 아니라 도구와 정책이었다

### 확인

- BE 단위 511개, PMD·CPD 통과. 통합: `QuestionAnswerIntegrationTest` 38(새 소명 대기 일괄, 집계), `AssistantToolScopeIntegrationTest` 26(집계 두 URL 남의 데이터 차단), `UserMemoryIntegrationTest` 11, `ApiContractIntegrationTest` 2. 일괄 대상 필터를 되돌리면 새 테스트가 실패하는 것을 봤다
- AI pytest 319개, ruff 통과

### 남은 것 · 아는 문제

- 도구 확장과 지시문 변경 뒤 실모델 시나리오를 돌리지 않았다(LLM 비용 한도). 배포 뒤 몇 턴으로 본다
- 질문 화면의 일괄 답변 버튼 노출 조건(남은 그룹 5개 이하)은 프론트에 그대로 있다

## 23:20 거래 집계 API 를 API Tree 와 계약 테스트에 더함

- CI 의 `ApiContractIntegrationTest` 가 스웨거에만 있는 `GET /transactions/stats` 로 실패했다. api.md API Tree 와 테스트의 엔드포인트 목록에 더했다. 로컬에서 그 테스트 2개 통과

## 23:45 일괄 답 범위(요일·기간·금액)

- 브랜치: feature/answer-scope
- 주요파일: QuestionScope.java, QuestionAnswerService.java, ai/assistant/tools.py, frontend/src/components/assistant/logic.ts

### 한 일

- `POST /questions/bulk-answer` 에 `scope`(days·from·to·minAmount·maxAmount), `GET /questions/summary` 에 같은 쿼리. 거래가 모두 범위 안인 그룹만 답하거나 센다
- Really `propose_answers` 항목과 `propose_bulk_answer` 에 범위. 범위 없이 담으면 카드에 「(주말 N건 포함)」을 붙인다
- 프론트 카드 적용이 범위째 보내고, 범위가 다르면 같은 답이어도 따로 보낸다. 목업도 범위를 따른다

### 왜 이렇게 했나

- 배포 뒤 실사용에서 「김밥천국 주말 결제는 전부 개인」에 Really 가 김밥천국 473건 카드를 만들었다. 평일 건으로 보이는 314건이 섞였다(앞서 본 평일 314 + 주말 159 와 같은 수. DB 로 다시 세지는 못함). 카드와 서버가 가맹점·질문 종류로만 대상을 골랐다
- 처음엔 「소명 대기만」 표시를 생각했으나, 사용자는 요일·기간·금액으로 말하고 소명 대기는 내부 상태라 일반 범위로 했다(사용자 제안)
- 「주말」 낱말이 있는데 범위가 없으면 거절하는 장치는 두지 않았다. 「주말이든 평일이든 다」를 막고 「토요일」은 놓친다(사용자 결정). 대신 카드에 주말 건수를 보여 [적용] 전에 알아채게 한다
- 답은 그룹마다 하나라 범위에 걸친 그룹(가맹점 단위)은 뺀다

### 확인

- BE 단위·PMD·CPD 통과(`QuestionScopeTest` 3). 통합 `QuestionAnswerIntegrationTest` 39, `ApiContract` 2, `AssistantToolScope` 26. 범위 필터를 빼면 새 통합 테스트가 3건 답해 실패하는 것을 봤다
- AI pytest 325, ruff. FE typecheck·lint·check:tokens, vitest 419

### 남은 것 · 아는 문제

- 실모델이 범위를 채우는지는 배포 뒤 한두 턴으로 본다
- 기억으로 채우기(`MemorySuggestionService`)는 범위를 모른다. 「주말 김밥천국은 개인」 기억이 평일 그룹 제안에도 걸릴 수 있다
