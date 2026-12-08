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
