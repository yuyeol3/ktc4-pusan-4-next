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

## 17:10 산학협력실무 최종 발표 슬라이드

- 브랜치: docs/final-presentation, 커밋 71eee68d
- `docs/final-presentation/index.html`: 12/11 수업 최종 발표용 웹 슬라이드 15장. 주제와 선택 이유, 개발 결과(구조, 화면, 숫자, 라이브 시연), 카테캠 이후 개선(멘토 피드백 대응, 기억과 신뢰 경계, 1만 건 성능, pickle 이전), 의의와 한계 순서다.
- 디자인은 프론트 토큰(Pretendard, 흰 바탕, accent #2C6AE8, 판정색은 판정 배지에만)을 쓰고, 10/23 수업 시연 페이지(taxmate-midterm-slides/demo-day)의 슬라이드쇼 방식(←/→, F 전체 화면, 화면에 맞춰 줄이기)과 영수증·도장 표지를 가져왔다.
- 화면 GIF 는 `docs/img/readme/` 를 상대 경로로 쓴다. 데모 서버 주소는 `ktc4-pusan-4.duckdns.org` 만 적었다(사용자 결정).
- 확인: 헤드리스 Chrome 1440x900 으로 15장을 찍어 넘침과 겹침을 봤다.
- 남은 것: 기억 화면(9장)은 HTML 로 다시 그린 예시이고 숫자는 지어 넣었다(슬라이드에 예시라고 표시). 시연 순서의 「스타벅스 센텀점」 예시가 시연 데이터에 있는지 확인하지 않았다. 화면 GIF 는 카테캠 기간 것이다.

## 21:52 발표에서 pickle 임시 배포 내용 빼기

- 브랜치: docs/final-presentation, 커밋 40d7fc96
- 「AWS가 끝난 뒤 학교 VM 한 대로」 슬라이드를 지우고(15장 → 14장), 개요 표의 「AWS 운영 종료」 줄, 성능 표의 gzip 업로드 줄(pickle 앞단 nginx 1MB 한도 우회)을 뺐다. 한계의 「운영」 줄은 VM 기한·백업 얘기를 빼고 「대량 처리」로 남겼다.
- 왜: pickle 은 AWS 가 끝나 시연용으로 임시로 올린 것이고, 카테캠 때 구성(blue·green 무중단 배포, CloudWatch)보다 못하다. 핵심 기술도 아니라 "카테캠 이후 개선"에 넣지 않는다(사용자 판단).

## 22:05 발표 슬라이드를 GitHub Pages 로 띄우기

- 브랜치: docs/final-presentation, 커밋 237dc99a
- 빈 `docs/.nojekyll` 을 더했다. Pages 를 develop 의 `/docs` 로 켜면 `https://yuyeol3.github.io/ktc4-pusan-4-next/final-presentation/` 에서 열린다.
- 왜: 발표장 PC 에서 주소 하나로 열려고. pickle VM 은 프론트 빌드만 서빙하고, 거기에 올리면 이미지와 Caddy 를 바꿔 서비스가 다시 뜬다. Jekyll 은 docs 의 마크다운까지 빌드해 `{{` 같은 문법에서 깨질 수 있어 끈다.
- repo 가 public 이라 docs 전체가 웹으로 열려도 새로 드러나는 내용은 없다.

## 22:21 발표에 멘토 총평과 세무사 미팅 반영

- 브랜치: docs/presentation-mentor-feedback, 커밋 c6406495
- 8장(카테캠 이후 개선) 지적 문구를 멘토 총평 원문으로 바꾸고 "클라이언트가 전달하는 대화 이력에 대한 검증이 미흡" 줄을 더했다(기억만 이번 턴 메시지로 막았고 이력 자체 검증은 남음). 12장(의의)에 총평 강점 한 줄을 인용했다.
- 4장 「현직 세무사 두 분에게 직접 물었습니다」를 새로 넣었다(15장). 1차 메모의 "애매한 세모를 얼마나 잘 처리하느냐가 핵심", 1·2차에서 들은 것과 반영을 3개씩 적었다. 반영 내용은 팀 문서(docs/site 「세무사 미팅」)에서 반영이 확인된 것만 골랐다. 사진 두 장은 같은 페이지의 base64 이미지를 `docs/final-presentation/img/` 로 꺼냈고, 세무사 얼굴과 주변 손님 모자이크를 확인했다. 따옴표 안 문장은 사용자 메모를 입말로 다듬은 것이다.
- 14장(한계)은 기능·결과물의 아쉬움만 남겼다(사용자 요청): 대상 범위, 카드 밖 경비, 품목을 모름, 근거 추론, 기억의 위험, 세무사 프로그램. 협업 기록, E2E, 실사용자 검증, 평가 규모, 대화 이력은 뺐다. 카드 파서가 KB·IBK 뿐이고 회계 프로그램 연동이 없는 것은 코드에서 확인했다.
- 15장 팀원을 발표자(강민규, 최유렬)와 카테캠에서 함께한 팀원으로 나눴다.
- 확인: 바뀐 장을 헤드리스 Chrome 1440x900 으로 찍어 봤다.
