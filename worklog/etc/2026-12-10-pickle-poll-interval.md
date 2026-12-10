# pickle 배포 폴링 주기 30초 단축 및 ls-remote 선검사 추가

- 브랜치: chore/pickle-poll-30s
- 커밋: 3af2aa57 (1개)
- 주요파일: deploy/pickle/ktc4-pickle-poll.timer, deploy/pickle/poll.sh, docs/deployment-pickle.md

## 한 일

- `deploy/pickle/ktc4-pickle-poll.timer` 의 `OnUnitActiveSec` 을 `2min` 에서 `30s` 로 줄이고 `AccuracySec=5s` 를 추가해 systemd 기본 정확도(1분)로 주기가 뭉개지지 않게 했다.
- `deploy/pickle/poll.sh` 가 매번 `git fetch --depth 50` 을 돌리기 전에 `git ls-remote origin "refs/heads/$branch"` 로 원격 커밋 SHA 를 먼저 읽고, `/opt/ktc4/current-sha` 와 같으면 fetch 없이 즉시 종료하게 했다.
- `docs/deployment-pickle.md` 의 자동 배포 주기를 `30초마다` 로 갱신했다.

## 왜 이렇게 했나

- 웹훅 포트(10000번)를 별도로 열어 인증 토큰·Caddy/TLS 프록시·fallback 타이머까지 관리하기보다, 임시 운영 환경(12/28까지)에서는 기존 풀(pull) 구조 그대로 폴링 주기만 30초로 줄이는 편이 관리 포인트 없이 배포 대기 시간을 줄일 수 있기 때문이다.
- 변경이 없는 30초 주기마다 `git fetch` 를 수행하지 않고 `git ls-remote` 로 한 줄만 확인해 유휴 디스크 I/O 를 없앴다.

## 확인

- `bash -n deploy/pickle/poll.sh` 통과 및 `poll.sh` LF 줄바꿈 확인
- `git ls-remote origin "refs/heads/develop"` 출력 형식(`<sha>\trefs/heads/develop`) 확인

## 남은 것 · 아는 문제

- `vm-setup.sh` 가 `.timer` 파일을 `/etc/systemd/system/` 로 복사해 두는 구조이므로, 머지 후 VM 에서 `.timer` 복사 및 `systemctl daemon-reload && systemctl restart ktc4-pickle-poll.timer` 를 1회 실행해야 30초 주기가 적용된다.
