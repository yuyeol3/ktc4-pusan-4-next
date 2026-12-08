# 판정 run 이 거래 묶음마다 쿼리를 한 번씩 보내게

- 브랜치: perf/judgment-run-batch
- 커밋: 51e6a7fc..f0120bc2 (2개)
- 주요파일: JudgmentRunner.java, JudgmentService.java, JudgmentExecutor.java, TransactionRecordRepositoryCustomImpl.java

## 한 일

- 판정 run 이 거래를 1,000건 묶음마다 한 트랜잭션으로 판정한다(`JudgmentRunService.judgeChunk`). 묶음 안에서는 같은 쿼리를 거래마다 보내지 않고 한 번씩 보낸다.
  - 거래를 id 순으로 한꺼번에 잠그고 읽는다(`findAllByIdForUpdate`).
  - 다음 revision 을 한 쿼리로 구한다(`findLatestRevisions`).
  - 판정을 모두 넣은 뒤 질문을 넣는다. 섞어 넣으면 JDBC 배치가 끊긴다.
  - 조문 연결, 현재 판정 갱신(활성 수정이 있는 거래는 건너뜀), 이전 revision 대기 질문 취소, run 항목 성공 처리를 각각 한 문장으로 보낸다.
- 묶음이 실패하면 그 묶음만 기존 1건 경로로 다시 판정해 실패 거래를 기록한다.
- 판정 계산(사용자 확인, 엔진, 명령 만들기)은 `JudgmentExecutor.command` 로 뽑아 1건 경로(답변, 재판정)와 같이 쓴다. 1건 경로는 그대로다.
- `JudgmentRunIntegrationTest` 에 다시 돌린 run 이 revision 2 를 만들고, 이전 revision 의 대기 질문을 취소하고, 수정한 거래의 현재 판정은 그대로 두는 테스트를 더했다.

## 왜 이렇게 했나

- 운영에서 1만 건 판정이 10초쯤 걸렸다. 엔진만 재면 1만 건에 약 50ms 라 시간은 거의 DB 왕복이었다. 거래 1건마다 12번 왕복했다.
- 처음엔 묶음(트랜잭션) 크기만 키워 봤는데 오히려 느려졌다(200건 78초, 1,000건 186초, 업로드 전체는 9분 넘음). 쿼리마다 Hibernate 가 영속성 컨텍스트 전체를 dirty check 하며 flush 해서 묶음이 클수록 제곱으로 늘었다. 그래서 쿼리 자체를 묶음 단위로 바꿨다.
- 묶음 크기는 측정으로 정했다(아래). 화면은 진행률을 1초마다 읽고 1,000건 묶음 하나가 약 0.9초라 진행률 표시가 달라지지 않는다. 쪼갤수록 왕복만 는다(사용자 결정).
- 거래를 id 순으로 잠가 같은 거래를 잠그는 다른 run 과 순서가 엇갈리지 않게 했다.

## 확인한 것

- 로컬 측정(PC, Testcontainers Postgres, 커밋하지 않은 측정용 `JudgmentRunBenchmarkIntegrationTest`), 1만 건:

| | 시간 | DB 왕복 |
| --- | --- | --- |
| develop (1건씩) | 91.5초 | 125,732 |
| 일괄, 묶음 50 | 14.4초 | 3,437 |
| 일괄, 묶음 200 | 11.1초 | 1,366 |
| 일괄, 묶음 1,000 | 8.7초 | 944 |

- 판정별 건수, 금액, 조문 수, 질문 수가 develop 과 같았다(가능 1,991건 336,916,000원, 확인 필요 4,626건, 불가 3,383건).
- 백엔드 `gradlew check` 통과(단위 463, 통합 328, 실패 0).
- 새 테스트는 현재 판정 갱신의 활성 수정 조건을 빼도, 이전 대기 질문 취소를 빼도 각각 실패한다.

## 남은 것 · 아는 문제

- 로컬은 왕복 한 번이 약 0.66ms 라 운영(Linux)보다 느리다. pickle VM 에서 다시 잰다.
- 묶음이 최대 1,000개 거래 행을 잠근다. 같은 거래 여러 건에 답하는 요청과 겹치면 교착이 날 수 있고, 그때 run 쪽은 1건 경로로 다시 판정한다.
- 남은 8.7초 중 DB 실행은 절반쯤이고 나머지는 Hibernate 엔티티 처리로 보이지만 나눠 재지 않았다.
- 매칭 실패 로그(unmatched log)는 IDENTITY id 라 여전히 1건씩 넣는다.

## 14:50 인증 메일을 응답 뒤 메일 스레드에서 보내기

- 브랜치: feature/async-verification-mail, 커밋 02a9fbac
- 가입 인증, 비밀번호 재설정 코드 메일을 요청 스레드에서 보내지 않고 전용 풀(`VerificationMailExecutorConfiguration`, 스레드 4개, 대기열 200)에 넘긴다. 발송이 실패하거나 대기열이 차면 하루 횟수를 돌려주고(`store.refund`) 로그만 남긴다. 502 `EMAIL_SEND_FAILED` 를 없앴다(`api.md`, 컨트롤러 문서, 화면 분기). 화면 안내는 "1분 뒤 코드를 다시 받아 주세요"를 더했다.
- 왜: Gmail SMTP 를 기다려 응답이 약 5초였다. 실패를 응답으로 알리는 것 말고는 동기로 얻는 게 없었다. 재발송 대기(60초)는 원래 실패해도 남고 코드도 지우지 않아, 사용자가 겪는 흐름은 "1분 뒤 다시 받기"로 같다(사용자 결정). 비밀번호 재설정은 가입한 이메일만 메일을 보내느라 느려, 응답 시간으로 가입 여부가 드러나던 문제도 사라진다.
- 테스트: `RecordingVerificationMailSender.lastCode` 가 코드가 올 때까지 최대 5초 기다린다. 발송 실패 테스트는 204 를 받고 메일 스레드가 하루 횟수를 0 으로 돌려놓는 것과 재발송 대기가 남는 것을 본다.
- 확인: 백엔드 `gradlew check`(단위 463, 통합 329), 프론트 typecheck, lint, 테스트 397 통과. 로컬 pickle 스택에서 실제 Gmail 발송 응답이 약 5초에서 0.48초로 줄었다. 가입하지 않은 이메일의 재설정 요청은 6ms.
- 남은 것: 배포로 서버가 멈추면 대기열의 메일은 10초까지 마저 보내고 나머지는 사라진다. 사용자가 다시 받으면 된다.

## 15:00 실수로 커밋한 측정용 테스트를 추적에서 빼기

- 브랜치: chore/untrack-bench-tests, 커밋 216403fa
- 바로 앞 PR(#7)에서 `git add -A backend/src` 로 커밋하지 않던 측정용 테스트 두 개(`JudgmentRunBenchmarkIntegrationTest`, `EngineTimingTest`)가 함께 들어갔다. 다른 측정용 테스트처럼 로컬에만 두려고 추적에서 뺐다(파일은 로컬에 남김).

## 16:00 비서 하루 토큰 한도, 대화 기록 길이 상한, pickle 분류 끄기

- 브랜치: feature/assistant-token-budget, 커밋 7b45739b
- AI 서버가 턴마다 쓴 토큰 합(`usage.total_tokens`)을 응답 `tokens` 로 준다. 백엔드 `AssistantTokenBudget` 이 Redis 에 사용자별, 전체 하루(한국 시각) 사용량을 센다. 턴을 시작하기 전에 다 썼으면 `429 ASSISTANT_RATE_LIMITED`(Retry-After 는 한국 자정까지, 화면은 이미 "내일" 안내를 한다). 한도는 설정(`app.assistant.daily-tokens-per-user` 10만, `daily-tokens-total` 70만).
- AI 서버는 대화 기록을 최근 것부터 6,000자까지만 모델에 보낸다(`agent.HISTORY_CHARS`). 기록은 매 LLM 호출에 다시 실려, 요청 한도(20개 x 2,000자)를 다 보내면 한 턴이 수십만 토큰이 될 수 있었다.
- 한도 근거: 평가 셋 6턴을 pickle luna 로 재 보니 턴당 약 2,300~8,200 토큰(평균 약 5,800). pickle 콘솔 문서 기준 유료 모델(luna)은 하루 토큰 한도 없이 총액 0, 하루 토큰 한도(100만)는 자체 서빙 모델에만 있다. 전체 70만/일이면 12/28 까지 다 써도 약  다(사용자가 알려 준 시험 호출 단가로 추정).
- Redis 는 `volatile-lru` 라 메모리가 차면 카운터가 지워져 한도가 풀릴 수 있다. 지금 사용량 1.2MB/48MB 이고, 최종 상한은 게이트웨이 총액(0, credit_exhausted)이 지킨다. `noeviction` 은 찼을 때 로그인까지 깨져 그대로 뒀다. 정확한 상한이 필요해지면 카운터를 Postgres 로 옮긴다.
- 같이 고친 버그: #3 의 한글 금액 정규식이 숫자끼리 이어 붙는 갈래를 허용해 긴 숫자(30자리)에서 끝나지 않았다(ReDoS). 숫자 뒤에는 단위가 오게 바꾸고 5,000자리 시간 테스트를 더했다. 대화 기록 테스트("0"x2000)가 멈춰서 찾았다.
- pickle 분류를 다시 껐다(`CLASSIFY_ENABLED=false`). pickle 게이트웨이에 `/v1/decisions` 가 없다(404 unknown_endpoint). #6 은 이걸 확인하지 않고 켰다. 자체 서빙 모델(`pickle-general`)로 채팅 방식 분류를 만드는 것은 배포 확인 뒤에 한다(사용자 제안).
- 확인: AI 테스트 257, ruff, 백엔드 check(단위 463, 통합 331). 새 한도 테스트는 한도 확인을 빼면 실패한다.

## 18:40 큰 업로드 본문 gzip (pickle nginx 1MB 한도)

- 브랜치: feature/gzip-upload-body, 커밋 3f339e3f
- 사용자가 pickle 에 1만 건을 올리자 413 이 났다. 크기를 바꿔 보내 보니 0.5MB 는 VM 까지 와서 401, 1MB 부터 `nginx/1.30.8` 의 413 이다. backend, Caddy 로그에 요청이 없었다. pickle 앞단 nginx 의 기본 한도(1m)로 보이고, 관리자에게 바꿔 달라고 하는 건 어렵다고 사용자가 판단했다.
- 업로드는 파일이 아니라 화면이 읽은 행을 JSON 으로 보낸다(multipart 한도와 무관). 화면이 본문 256KB 이상이면 `CompressionStream('gzip')` 으로 압축해 `Content-Encoding: gzip` 을 붙이고, 백엔드 `GzipRequestFilter` 가 풀어 넘긴다. 풀린 크기는 50MB 까지 읽고 넘거나 gzip 이 아니면 400.
- 크기: 실제 모양의 1만 행 본문 2.24MB 가 gzip 304KB(7.5배). 1MB 안에 약 3만 3천 건이 들어간다.
- 쪼개 올리기(여러 요청으로 나눠 서버가 합치기)는 API 와 멱등 처리가 바뀌어 쓰지 않았다. 포트포워딩으로 nginx 를 건너는 것은 https 를 따로 해야 해서 쓰지 않았다.
- 확인: 백엔드 check(단위 464, 통합 333). 새 테스트는 gzip 업로드 201, 깨진 gzip 400, 50MB 초과에서 읽기 실패(상한 검사를 빼면 실패함). FE vitest 399, typecheck, eslint. 실제 pickle 에서 1만 건 업로드는 배포 뒤 사용자 확인이 필요하다.

## 22:15 postgres 이미지 빌드에 ICU 헤더 추가

- 브랜치: fix/pg-bigm-icu, 커밋 e0c4af6e
- #19 머지 뒤 pickle images 의 postgres 빌드가 pg_bigm 컴파일에서 `unicode/ucol.h: No such file or directory` 로 실패했다. 매트릭스가 fail-fast 라 web 빌드도 취소됐다. Dockerfile 은 초기 설정 뒤 바뀌지 않았으니 베이스 이미지(`pgvector/pgvector:pg17`)의 서버 헤더가 ICU 를 요구하게 바뀐 것으로 본다. apt 설치에 `libicu-dev` 를 더했다.
- VM 은 한 커밋의 이미지 네 개가 다 있어야 배포해서 #19 로는 다시 뜨지 않았다(이전 버전 유지).
- 확인: 이 브랜치에서 워크플로를 수동으로 돌려 네 이미지 빌드를 본다.
