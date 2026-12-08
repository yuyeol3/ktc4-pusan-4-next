# pickle 임시 배포

AWS 운영(docs/deployment.md)이 끝나 부산대 pickle VM 에 임시로 올린다. 파일은 `deploy/pickle/` 에 있다.

## 운영 구성과 다른 점

| | AWS 운영 | pickle |
|---|---|---|
| 서버 | EC2 t3.medium(2 vCPU, 4 GiB) | VM 1 vCPU, 2 GiB, 디스크 32 GiB, 2026-12-28 까지 |
| 배포 | release push → ECR → SSM → blue/green | develop push → GHCR → VM 이 2분마다 가져가 `up.sh`(아래 자동 배포) |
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
```

판정 카드가 인용하는 건 소득세법(001565)과 시행령(003956)뿐이라 두 법령만 받는다. RAG 임베딩(`pipeline.reindex`)은
규칙 초안 생성에만 쓰여 사용자 흐름에는 필요 없다.

## 자동 배포 (VM 이 가져가는 방식)

`develop` 에 push 되면 `.github/workflows/pickle-images.yml` 이 backend, ai, web, postgres 이미지를 빌드해
`ghcr.io/<owner>/<repo>/<이름>:<커밋 SHA>` 로 올린다. VM 의 systemd 타이머가 2분마다 `deploy/pickle/poll.sh` 를 돌려
`develop` 의 새 커밋을 보고, 그 커밋의 이미지 네 개가 모두 있으면 받아서 `up.sh` 로 띄운다. 이미지가 아직 없으면(빌드 중)
다음 차례에 다시 본다. VM 으로 들어오는 경로(SSH 포트포워딩 등)가 필요 없다.

### VM 최초 준비 (웹 터미널)

```bash
# Docker Engine 과 Compose 플러그인: https://docs.docker.com/engine/install/ubuntu/
# 메모리가 2 GiB 라 swap 을 둔다
sudo fallocate -l 2G /swapfile && sudo chmod 600 /swapfile && sudo mkswap /swapfile && sudo swapon /swapfile
echo '/swapfile none swap sw 0 0' | sudo tee -a /etc/fstab

sudo mkdir -p /opt/ktc4 /etc/ktc4
sudo git clone https://github.com/yuyeol3/ktc4-pusan-4-next.git /opt/ktc4/repo
sudo cp /opt/ktc4/repo/deploy/pickle/pickle.env.example /etc/ktc4/pickle.env
sudo chmod 600 /etc/ktc4/pickle.env
sudoedit /etc/ktc4/pickle.env      # IMAGE_PREFIX=ghcr.io/yuyeol3/ktc4-pusan-4-next, APP_AUTH_COOKIE_SECURE=true, 비밀번호와 키

sudo cp /opt/ktc4/repo/deploy/pickle/ktc4-pickle-poll.* /etc/systemd/system/
sudo systemctl daemon-reload
sudo systemctl enable --now ktc4-pickle-poll.timer
journalctl -u ktc4-pickle-poll.service -f
```

그다음 pickle 콘솔의 VM 「도메인·포트」에서 플랫폼 서브도메인을 `WEB_PORT`(기본 8080)에 연결한다.
첫 배포가 끝나면 법령 조문을 받는다(위 「법령 조문 채우기」, VM 의 DB 는 로컬과 따로다). 법령 OC 에 VM 이 밖으로 나가는 IP
(`curl -s https://ifconfig.me`)가 등록되어 있어야 한다. 명령의 `--env-file` 은 `/etc/ktc4/pickle.env`,
`-f` 는 `/opt/ktc4/repo/deploy/pickle/compose.yaml` 로 바꾸고 `IMAGE_TAG=$(cat /opt/ktc4/current-sha)` 를 앞에 붙인다.

카카오 로그인은 pickle 에서 쓰지 않는다. 키를 넘기지 않아 화면은 카카오 버튼을 숨기고 서버는 카카오 로그인에 503 을 준다.
