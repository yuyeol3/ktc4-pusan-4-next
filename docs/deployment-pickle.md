# pickle 임시 배포

AWS 운영(docs/deployment.md)이 끝나 부산대 pickle VM 에 임시로 올린다. 파일은 `deploy/pickle/` 에 있다.

## 운영 구성과 다른 점

| | AWS 운영 | pickle |
|---|---|---|
| 서버 | EC2 t3.medium(2 vCPU, 4 GiB) | VM 1 vCPU, 2 GiB, 디스크 32 GiB, 2026-12-28 까지 |
| 배포 | release push → ECR → SSM → blue/green | 로컬에서 빌드한 이미지를 VM 으로 옮기고 `up.sh` |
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
