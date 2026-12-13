# 검수된 기억 규칙만 저장하고 이전 파생 캐시를 재생성

- 브랜치: `fix/memory-rule-scope`
- AI의 의미 검수와 평가 결과는 `worklog/ai/2026-12-11-memory-dedupe.md`의 마지막 절에 기록했다.

## 한 일

- `MemoryCompileReply`에 nullable `verified`를 더했다. `MemoryRuleCompiler`는 토큰 사용량을 기록한 뒤 `verified=true`인 응답만 저장한다. 배포 중 구버전 AI가 응답하면 미컴파일 상태로 남겨 다음 조회에서 다시 시도한다.
- 유료 검수가 추가되어 컴파일 호출 전 기존 `AssistantTokenBudget.check`를 실행한다. 한도가 소진됐거나 확인할 수 없으면 기억은 보존하고 AI 호출을 생략한다.
- V26은 `user_memory_rule` 파생 캐시와 `user_memory.rules_compiled_at`만 비워 다음 조회에서 새 경로로 재생성한다. 컬럼·원문·기존 UserFact·판정은 바꾸지 않는다. 운영 DB에 직접 적용하지 않았다.
- API/비서 문서에 검수 모델·비용·구버전 응답·캐시 재생성·의미 검수의 한계를 반영했다.

## 확인

- 구버전 AI 응답을 저장하지 않는 단위 테스트와 토큰 한도 확인 실패 시 AI를 호출하지 않는 테스트가 각각 수정 전 실패하고 수정 후 통과했다.
- `MemoryRulesMigrationUpgradeIntegrationTest`: V25 DB에 기억·컴파일 규칙·기억 근거 답변을 넣은 뒤 최신 마이그레이션을 적용한다. V26 추가 전 캐시가 남아 실패했고, 추가 후 캐시만 지워지고 원문·답·근거가 남는 것을 확인했다.
- `gradlew test pmdMain cpdMain`: 단위 516개 중 515개 통과·1개 기존 스킵, PMD/CPD 완료. PMD 전체 경고 26개, 변경한 운영 파일 경고 0개.
- PostgreSQL 통합 테스트: `UserMemoryIntegrationTest` 11개와 `MemoryRulesMigrationUpgradeIntegrationTest` 1개 통과. 최종 한도 확인 변경 후 같은 12개를 다시 확인한다.
- 로컬 측정용 미추적 벤치마크 두 파일은 수정하거나 커밋하지 않는다.

## 남은 것

- 모델 의미 검수는 합성 별도 평가 7/8로 정상 제안 누락이 남아 있어 초안 PR이다. 자동 머지·배포하지 않는다.
- 기억을 근거로 이미 적용된 답은 사용자가 확인한 데이터라 캐시 무효화와 함께 일괄 취소하지 않았다. 실제 잘못 적용된 답을 구분하는 별도 검토가 필요하다.

## 최종 확인

- 한도 확인까지 포함한 최종 코드로 `UserMemoryIntegrationTest` 11개와 `MemoryRulesMigrationUpgradeIntegrationTest` 1개를 다시 실행해 12개 모두 통과했다(1분 31초).
- 최종 `git diff --check` 통과. 실제 서버의 데이터·설정은 변경하지 않았고, 배포 없이 초안 PR로 올린다.
