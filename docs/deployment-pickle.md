# pickle 임시 배포

AWS 운영(docs/deployment.md)이 끝나 부산대 pickle VM 에 임시로 올린다. 파일은 `deploy/pickle/` 에 있다.

## 운영 구성과 다른 점

| | AWS 운영 | pickle |
|---|---|---|
| 서버 | EC2 t3.medium(2 vCPU, 4 GiB) | VM 1 vCPU, 2 GiB, 디스크 32 GiB, 2026-12-28 까지 |
| 배포 | release push → ECR → SSM → blue/green | develop push → GHCR → VM 이 30초마다 가져가 `up.sh`(아래 자동 배포) |
| TLS | Caddy 가 인증서 발급 | pickle 플랫폼 서브도메인이 https 를 끝내고 VM 의 HTTP 포트(`WEB_PORT`)로 넘긴다 |
| 로그, 백업, 모니터링 | CloudWatch, S3 | json-file 만. 백업과 모니터링 없음 |
| LLM | 캠프 게이트웨이 | pickle 게이트웨이 `https://llm.pcl.kr/v1`(유료 모델 총액 한도가 있다) |
| 메모리 상한 | 합 약 3 GiB | 합 약 1.6 GiB. backend `-Xmx448m`, 판정 run 워커 1개, postgres `shared_buffers=64MB` |

로컬 측정(2026-12-08): 띄운 직후 메모리 합 약 535 MiB(backend 376, ai 90, postgres 52).

## 로컬에서 띄우기

```bash
cp deploy/pickle/pickle.env.example deploy/pickle/pickle.env   # DB_PASSWORD, APP_AUTH_JWT_SECRET 채우기
# 로컬은 http 라 APP_AUTH_COOKIE_SECURE=false
docker compose --env-file deploy/pickle/pickle.env -f deploy/pickle/compose.yaml --profile job build postgres backend ai web-files
bash deploy/pickle/up.sh
```

## 법령 조문 채우기

판정은 `statute_version` 의 조문을 인용한다. 비어 있으면 판정이 `RULE_PROCESSING_FAILED` 로 실패한다.
`LAW_API_OC=test` 는 2026-12 기준 막혀 있다(「서버장비의 IP주소 및 도메인주소를 등록」 오류). 국가법령정보 공동활용에서
발급받은 OC 에 호출하는 곳의 IP 를 등록한 뒤 넣는다.

```bash
C="docker compose --env-file deploy/pickle/pickle.env -f deploy/pickle/compose.yaml"
$C run --rm --no-deps -T ai-job python -m pipeline.law_sync --target law --law 001565 --law 003956
$C run --rm --no-deps -T ai-job python -m pipeline.law_sync --target law --law 001565 --law 003956 --history-since 2024-01-01
$C run --rm --no-deps -T ai-job python -m pipeline.law_sync --target admrul
```

판정 카드가 인용하는 건 소득세법(001565), 시행령(003956)과 국세청 고시 하나(업무용승용차 카드 R-070 의
`업무용승용차운행기록방법에관한고시#2104628`)다. 고시는 국세청 행정규칙 전체(`--target admrul`, 약 3분)를 받아 채운다.
OC 에 행정규칙 **목록과 본문**이 둘 다 신청되어 있어야 한다. 고시가 없으면 R-070 에 걸린 거래가 전부 판정 실패한다
(`Expected one effective statute version`, 2026-12-08 pickle 에서 414건). RAG 임베딩(`pipeline.reindex`)은
규칙 초안 생성에만 쓰여 사용자 흐름에는 필요 없다.

## 자동 배포 (VM 이 가져가는 방식)

`develop` 에 push 되면 `.github/workflows/pickle-images.yml` 이 backend, ai, web, postgres 이미지를 빌드해
`ghcr.io/<owner>/<repo>/<이름>:<커밋 SHA>` 로 올린다. VM 의 systemd 타이머가 30초마다 `deploy/pickle/poll.sh` 를 돌려
`develop` 의 새 커밋을 보고, 그 커밋의 이미지 네 개가 모두 있으면 받아서 `up.sh` 로 띄운다. 이미지가 아직 없으면(빌드 중)
다음 차례에 다시 본다. VM 으로 들어오는 경로(SSH 포트포워딩 등)가 필요 없다.

지금 띄운 커밋과 새 커밋 사이에 바뀐 파일이 `docs/`, `worklog/` 뿐이면 다시 띄우지 않고 기록만 한다.
다시 띄우면 backend 가 뜨는 15~30초 동안 사이트가 끊긴다. 코드가 바뀐 머지는 여전히 끊기므로 시연 중에는 머지하지 않는다.

### VM 최초 준비

VM 의 sudo 는 비밀번호가 필요해서, 처음 한 번은 사람이 `vm-setup.sh` 를 sudo 로 돌린다.
Docker 와 swap, repo, `/etc/ktc4/pickle.env`, 배포 타이머를 한 번에 준비하고, 로그인 사용자를 docker 그룹에 넣는다.
그 뒤 점검과 법령 받기는 SSH 로 sudo 없이 한다.

```bash
# 로컬에서: 채운 env 와 스크립트를 VM 홈으로 보낸다(키는 콘솔 VM 상세 「SSH 클라이언트」에서 받는다)
scp -i pickle-pusan4-demo.pem -o IdentitiesOnly=yes deploy/pickle/pickle.env deploy/pickle/vm-setup.sh pusan4-demo@ssh.pcl.kr:
# VM 에서(웹 터미널이나 SSH): IMAGE_PREFIX, WEB_PORT=8080, APP_AUTH_COOKIE_SECURE=true 는 스크립트가 맞춘다
sudo bash ~/vm-setup.sh ~/pickle.env ubuntu
journalctl -u ktc4-pickle-poll.service -f
```

VM 에서는 `llm.pcl.kr` 의 공인 주소로 https 가 닿지 않고 내부 주소로만 닿는다. `compose.yaml` 의 `ai` 에
`extra_hosts` 로 내부 주소를 박아 두었다. 비서가 `AI 서버` 오류를 내면 VM 에서
`getent hosts pickle.pusan.ac.kr` 의 10.x 주소가 바뀌지 않았는지 본다.

그다음 pickle 콘솔의 VM 「도메인·포트」에서 플랫폼 서브도메인을 `WEB_PORT`(기본 8080)에 연결한다.
첫 배포가 끝나면 법령 조문을 받는다(위 「법령 조문 채우기」, VM 의 DB 는 로컬과 따로다). 법령 OC 에 VM 이 밖으로 나가는 IP
(`curl -s https://ifconfig.me`)가 등록되어 있어야 한다. 명령의 `--env-file` 은 `/etc/ktc4/pickle.env`,
`-f` 는 `/opt/ktc4/repo/deploy/pickle/compose.yaml` 로 바꾸고 `IMAGE_TAG=$(cat /opt/ktc4/current-sha)` 를 앞에 붙인다.

주소는 둘이다(2026-12-08 연결). 둘 다 VM 의 8080 을 가리키고 https 는 pickle 이 처리한다.

- `https://pusan4-demo.pusan.dev`: 플랫폼 서브도메인.
- `https://ktc4-pusan-4.duckdns.org`: 「내 도메인 연결」. DuckDNS 의 A 를 `164.125.249.87`, TXT 를 콘솔이 준 `pv-…` 값으로 바꿨다.
  DuckDNS 는 TXT 를 하나만 두므로 구글 서치콘솔 인증값(`docs/deployment.md`)은 이때 지워졌다.

pickle 앞단 nginx 는 1MB 넘는 요청 본문을 413 으로 막는다(2026-12-08 확인, 바꿀 수 없음). 카드내역 업로드는 화면이
본문을 gzip 으로 보내 피한다. 1만 건이 약 300KB 다(api.md 업로드 절).

가맹점 분류는 pickle 게이트웨이에 `/v1/decisions` 가 없어 자체 서빙 `pickle-general` 에 채팅으로 묶어 묻는다(compose 의 `CLASSIFY_*` 기본값).
끄려면 `CLASSIFY_ENABLED=false` 로 둔다. 정확도와 지연은 `docs/category_decision_eval.md` 마지막 절.

카카오 로그인은 pickle 에서 쓰지 않는다. 키를 넘기지 않아 화면은 카카오 버튼을 숨기고 서버는 카카오 로그인에 503 을 준다.
