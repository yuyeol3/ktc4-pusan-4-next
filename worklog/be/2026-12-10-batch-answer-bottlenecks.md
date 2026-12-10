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
