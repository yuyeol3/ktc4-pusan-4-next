# pickle 자체 서빙 모델로 가맹점 분류

- 브랜치: feature/classify-chat
- 커밋: 3fec8f9f
- 주요파일: ai/classify/chat.py, deploy/pickle/compose.yaml, docs/category_decision_eval.md

## 한 일

- `ai/classify/chat.py`: 미분류 가맹점을 25개씩 묶어 `/v1/chat/completions` 에 묻고, `번호: 업종, 업종` 줄로 업종 1~3개를 받는다. `decisions.classify_all` 과 같은 약속(요청 순서, 실패와 마감은 null, 마감은 timedOut)이다. `CLASSIFY_API=chat` 일 때 `/classify/merchants` 가 이쪽을 쓴다.
- 백엔드는 `confidence` 를 null 로 받을 수 있게 했다(`Double`). 0.0 으로 저장되면 "확신 0" 으로 읽힌다.
- pickle compose 기본값: `pickle-general`, chat, 동시 4, 묶음 25, 호출 타임아웃 8초. pickle.env.example 은 분류를 켠다.
- `tools/exp_decision_cls/chat_eval.py`: 평가셋을 돌려 1등, 3등 안, 지연, 토큰을 잰다.

## 왜 이렇게 했나

- 사용자 제안(분류에만 자체 서빙 모델). pickle 에는 `/v1/decisions` 가 없고, 자체 서빙 모델은 돈이 들지 않는다.
- 동시 요청이 4개쯤이라(12개 동시 중 8개 429) 1건씩 물으면 200건에 약 50초다. 묶어서 묻는다.
- 처음에는 JSON 스키마로 받았는데 25개 묶음 하나가 15초였다. 출력 약 720토큰의 대부분이 들여쓰기 공백이었다. 업종을 번호로 받아도 14초, 정확도는 0.855 로 떨어졌다. 한 줄 형식으로 바꿔 4~6초가 됐다.
- 묶음 50개는 가끔 한 요청이 18초까지 늘었다. 25개, 마감 8초로 두면 실제 게이트웨이에서 100개가 4.2초였다.

## 남은 것 · 아는 문제

- 정확도는 repo 몫 139건만 쟀다(섞어서 3회, 1등 0.863~0.908, 3등 안 0.870~0.916). 어려운 몫(res, 상권정보)은 CSV 가 없어 못 쟀다. 문서의 Luna 기록(repo 1등 0.912)보다 조금 낮거나 비슷하다.
- 회마다 0.03~0.05 흔들린다. 지시문을 다른 셋으로 조정하지 않았다.
- 200개 가까이 오면 마감을 넘는 묶음이 생긴다. 백엔드는 늦은 가맹점을 다시 묻지 않아 그 가맹점은 추천 없이 올라간다.
- VM 의 `/etc/ktc4/pickle.env` 는 아직 `CLASSIFY_ENABLED=false` 다. 사용자가 sudo 로 바꿔야 켜진다.
- 확인: AI 테스트 262, ruff, 백엔드 check(단위 464, 통합 334). 새 통합 테스트는 확률 없는 답이 추천을 보여 주고 confidence, known 을 NULL 로 저장하는지 본다.
