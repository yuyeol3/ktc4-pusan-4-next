# AWS 대신 pickle VM 에 임시로 올리는 배포 구성

- 브랜치: chore/pickle-deploy
- 커밋: 32667337..946e86fe (3개)
- 주요파일: deploy/pickle/compose.yaml, deploy/pickle/poll.sh, .github/workflows/pickle-images.yml, docs/deployment-pickle.md

## 한 일

- `deploy/pickle/` 에 VM 한 대(1 vCPU, 2 GiB)용 compose 를 두었다. postgres, redis, backend, ai, Caddy(web) 이고 프론트 빌드(`web-files`)와 AI 작업(`ai-job`)은 `job` 프로필로만 돈다. 서비스마다 메모리 상한을 두고 합을 약 1.6 GiB 로 맞췄다(backend `-Xmx448m`, 판정 run 워커 1개, postgres `shared_buffers=64MB`).
- `up.sh` 는 DB, backend 를 띄운 뒤 `db/schema.sql`, `db/rag.sql` 을 넣고 ai, 프론트 파일, web 순으로 띄운다.
- `develop` push 때 `pickle-images.yml` 이 backend, ai, web, postgres 이미지를 GHCR 에 커밋 SHA 태그로 올린다. VM 의 systemd 타이머가 2분마다 `poll.sh` 로 새 커밋을 보고, 이미지 네 개가 다 있으면 받아서 `up.sh` 를 돌린다.
- `docs/deployment-pickle.md` 에 운영 구성과 다른 점, 로컬 실행, 법령 조문 채우기, VM 최초 준비를 적었다.

## 왜 이렇게 했나

- AWS 운영이 끝나 학교 인프라(pickle)에 발표용으로 임시로 올린다. VM 은 2026-12-28 까지다.
- VM 으로 들어오는 경로를 열지 않으려고 VM 이 이미지를 가져가는 방식으로 했다(사용자 제안). GitHub Actions 는 VM 에 접속하지 않는다.
- https 는 pickle 플랫폼 서브도메인이 끝내고 VM 의 HTTP 포트로 넘긴다. 그래서 Caddy 는 인증서 없이 `:80` 만 듣는다.
- `IMAGE_TAG` 는 env 파일에 두지 않는다. 두면 `poll.sh` 가 내보낸 커밋 태그를 덮는다.
- 로컬(Docker Desktop)에서 `up.sh` 로 띄워 보고 띄운 직후 메모리 합 약 535 MiB 를 확인했다.

## 남은 것 · 아는 문제

- 법령 조문이 비어 있으면 판정이 실패한다. `LAW_API_OC=test` 가 막혀 IP 를 등록한 OC 가 필요하다(사용자 확인 대기).
- pickle LLM 키를 아직 발급하지 않았다. 사용자가 발급해 VM 의 `/etc/ktc4/pickle.env` 에 넣는다.
- repo 가 private 이라 VM 이 clone 과 GHCR 이미지 pull 을 하려면 읽기 전용 토큰이 있거나 repo 와 이미지를 public 으로 해야 한다. 정하지 않았다.
- fork 에는 Actions 변수가 없어 web 이미지의 카카오 키(`vars.KAKAO_REST_API_KEY`)가 비어 있다. 카카오 로그인을 쓰려면 변수와 리다이렉트 주소를 등록해야 한다.
- 팀 repo 에서 가져온 워크플로(aws-release, Discord 알림 등)가 fork 에서도 돈다. secret 이 없어 실패만 하고 밖으로 나가는 것은 없다.
- 백업과 모니터링은 없다.

## 13:20 개인 repo 에서 쓰지 않는 팀 운영 워크플로 제거

- 브랜치: chore/drop-team-ci, 커밋 7219938c
- 지운 워크플로: aws-release, release-source(AWS 배포), assign-mentor, convention-check, notify-discord, pr-discord-notify, pr-review-reminder(멘토 지정과 Discord 알림), backend-code-health(PR 댓글 리포트). 남긴 것: backend-ci, ai-ci, pickle-images.
- 위 워크플로만 쓰던 `tools/pr_discord_bot.py` 와 테스트, 운영진이 관리하던 `.github/CODEOWNERS` 도 지웠다.
- README 의 배포 절, `docs/deployment.md` 머리에 AWS 운영이 끝났고 지금은 pickle 이라는 안내를 붙였다. `backend/README.md` 의 코드 건강도 절은 로컬 생성만 남겼다.
- 왜: 사용자 요청. fork 에는 secret 이 없어 이 워크플로들이 PR 마다 실패만 했고, private repo 라 Actions 시간도 한도가 있다. 코드 건강도 리포트는 백엔드 테스트를 한 번 더 돌려 시간을 두 배로 쓴다.

## 13:40 pickle 배포에서 카카오 로그인 설정 제거, repo public 전환

- 브랜치: chore/pickle-no-kakao, 커밋 4309d2d4
- pickle compose, env 예시, 이미지 워크플로에서 카카오 키 설정을 뺐다. 코드는 그대로다. 키가 비면 화면은 카카오 버튼을 숨기고(`kakaoAvailable`) 서버는 503 `KAKAO_LOGIN_UNAVAILABLE` 을 주도록 이미 되어 있다.
- 왜: 사용자 결정("카카오 로그인은 걍 빼죠"). pickle 서브도메인용 카카오 앱 설정을 하지 않는다.
- repo 를 public 으로 바꿨다(사용자 결정). VM 이 토큰 없이 clone 하고 GHCR 이미지를 받기 위해서다. 바꾸기 전에 팀 repo 이후 변경에 secret 이 없는지 확인했다(`pickle.env` 는 gitignore).

## 14:00 pickle 에서 가맹점 분류 켜기, 법령과 LLM 키 확인

- 브랜치: chore/pickle-classify-on, 커밋 4f24033d
- `pickle.env.example` 의 `CLASSIFY_ENABLED` 를 true 로 했다. 비어 있으면 backend 기본값(false)이라 LLM 분류가 꺼진다. 예시 주석의 "비서와 분류만 켠다"와 값이 어긋나 있었다.
- 사용자가 로컬 `pickle.env` 에 넣은 법령 OC 로 `law_sync` 가 돌았다(현행 4,944행, 2024-01-01 이후 지난 시행판 6,404행). pickle LLM 키로 비서, 분류 설정 각각 짧은 요청이 응답했다(`openai/gpt-6-luna`).
- VM 의 DB 는 따로라 VM 에서도 `law_sync` 를 돌려야 한다. OC 에 VM 의 IP 도 등록되어 있어야 한다.

## 16:20 pickle VM 준비 문서 보강

- 브랜치: docs/pickle-vm-steps, 커밋 b0b26a4a
- VM 준비 절의 `<owner>/<repo>` 를 실제 repo 로 채우고, 첫 배포 뒤 VM 에서 법령 조문을 받는 단계와 OC 에 VM IP 를 등록해야 한다는 점을 더했다. VM 의 DB 는 로컬과 따로라 로컬에서 받은 조문은 VM 에 없다.

## 16:50 pickle VM 준비 스크립트, LLM 게이트웨이 내부 주소

- 브랜치: chore/pickle-llm-internal-host, 커밋 d1178919
- SSH 로 VM(Ubuntu 26.04, 1 vCPU, 2 GiB)을 점검했다. ghcr.io, github, law.go.kr, smtp.gmail.com:587 은 닿는다. 밖으로 나가는 IP 는 164.125.221.122 다(법령 OC 에 등록할 값).
- `llm.pcl.kr` 은 공인 주소 164.125.249.87 로만 풀리는데 VM 에서 그 주소의 443 이 시간 초과다. `pickle.pusan.ac.kr` 이 함께 풀리는 내부 주소 10.125.122.161 로 보내면 401(키 필요)로 닿는다. compose 의 `ai` 에 `extra_hosts` 로 박았다. 내부 주소가 바뀌면 깨진다.
- VM 의 sudo 는 비밀번호가 필요하다. 비밀번호는 내(Claude)가 넣지 않으므로, 처음 준비를 `deploy/pickle/vm-setup.sh` 하나로 모아 사람이 한 번 sudo 로 돌리게 했다. 로그인 사용자를 docker 그룹에 넣어 이후 점검과 법령 받기는 SSH 로 한다. env 는 root:docker 640(docker 그룹은 이미 root 와 같은 권한).

## 17:20 VM 첫 배포, 법령 받기, sh 줄바꿈

- 브랜치: chore/pickle-sh-lf, 커밋 c49b76d6
- 사용자가 `vm-setup.sh` 를 sudo 로 돌렸고, 타이머가 8cd0db86 을 받아 2분 30초 만에 띄웠다. 다섯 컨테이너 모두 healthy, 메모리 1.9 GiB 중 약 0.9 GiB 사용. VM 안에서 웹 200, API 401(로그인 필요), AI 컨테이너에서 llm.pcl.kr 401(키 없이 닿음).
- VM 에서 법령을 받았다: 현재 조문 4,944행, 2024-01-01 뒤 지난 시행판 6,404행. OC 에 VM IP 가 이미 등록되어 있었다.
- 처음 돌린 `vm-setup.sh` 가 `set: pipefail\r` 로 멈췄다. 로컬에서 브랜치를 바꾸며 작업 트리 파일이 CRLF 가 된 뒤 scp 로 올렸다. `.gitattributes` 의 `deploy/*.sh` 가 하위 폴더를 덮지 않아 `deploy/**/*.sh` 로 넓혔다. 이 머지가 VM 자동 배포 확인용이기도 하다.

## 17:40 공개 주소 연결, 자동 배포 확인

- 브랜치: docs/pickle-domains, 커밋 fa5c6451
- #12 머지 뒤 3분 5초 만에 VM 이 f43cff2f 로 바뀌었다(이미지 빌드가 캐시로 빨리 끝난 경우). backend, ai, postgres 가 새 태그로 다시 떴다.
- 플랫폼 서브도메인 `pusan4-demo.pusan.dev` 와 내 도메인 `ktc4-pusan-4.duckdns.org` 를 8080 에 연결했다. DuckDNS 는 하위 이름(`_pickle-verify.…`)에도 도메인의 TXT 를 그대로 돌려줘서 TXT 하나로 소유 확인이 됐다. 이전 A 는 꺼진 팀 AWS 서버(52.78.114.159)였다. TXT 의 구글 서치콘솔 인증값은 지워졌다.
- 외부 브라우저로 두 주소 모두 화면이 열리고, 사용자가 가입한 계정으로 로그인된 홈 화면까지 확인했다.

## 18:00 문서만 바뀐 커밋은 다시 띄우지 않기

- 브랜치: chore/pickle-skip-docs-deploy, 커밋 4b340f51
- #13(문서만) 머지로 VM 이 backend 를 다시 띄웠고, 그 사이(14:29:26~41) 사용자의 로그인과 화면 요청이 `connection refused` 로 실패했다. 사용자가 "로그인이 안 된다"고 알렸다. 14:30:03 부터 정상.
- `poll.sh` 가 지금 커밋과 새 커밋의 차이가 `docs/`, `worklog/` 뿐이면 checkout 과 기록만 하고 다시 띄우지 않는다. 비교하려고 fetch 깊이를 50 으로 늘렸고, 지금 커밋이 그 안에 없으면 예전처럼 배포한다.
- 이미지 빌드를 문서 커밋에서 빼는(paths-ignore) 쪽은 쓰지 않았다. 코드 머지 직후 문서 머지가 오면 최신 커밋의 이미지가 없어 VM 이 코드 변경까지 배포하지 못한다.
- 확인: 임시 저장소에서 얕은 clone 으로 세 경우(코드가 낀 범위는 배포, 문서만은 건너뜀, 모르는 커밋은 배포)를 돌렸다. 실제 VM 확인은 다음 문서 머지로 한다.

## 18:10 문서만 바뀐 커밋 배포 동작 기록

- 브랜치: docs/pickle-docs-only-note
- `docs/deployment-pickle.md` 자동 배포 절에 문서만 바뀐 커밋은 다시 띄우지 않는다는 점과 시연 중 머지 금지를 적었다.
- 이 머지가 문서만 바꾸므로, VM 이 #14 대로 재시작 없이 `docs only` 로 넘어가는지 확인하는 데 쓴다.

## 19:30 R-070 고시 누락으로 판정 414건 실패

- 브랜치: docs/pickle-law-admrul, 커밋 8abd0d34
- 사용자가 pickle 에서 판정했더니 414건이 실패했다. 로그는 `Expected one effective statute version for 업무용승용차운행기록방법에관한고시#2104628-3`. R-070 이 국세청 고시를 인용하는데 VM 에는 소득세법과 시행령만 받았다. 배포 문서의 "카드가 인용하는 건 두 법령뿐"이 틀렸다(16:20 에 내가 쓴 문장).
- OC 에 행정규칙 API 가 없어 `--target admrul` 이 건너뛰었다. 사용자가 open.law.go.kr 에서 목록을 신청했지만 본문이 빠져 다시 거절됐고, 본문까지 신청한 뒤 받았다(5,389행, 200초). 고시 1~4조는 2025-04-01 시행판이고 실패한 거래는 모두 2026년 1~3월이라 다시 판정하면 된다.
- 문서의 법령 받기 절에 admrul 명령과 OC 신청 조건(목록과 본문)을 더했다.
