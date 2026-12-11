-- 이전 컴파일러는 구매 품목·요일 조건을 잃거나 용도에서 상각 선택까지 추론했다.
-- 파생 캐시만 비워 다음 조회에서 원문과 별도 검수를 거쳐 다시 만든다.
-- 기억 원문과 사용자가 이미 적용한 user_fact·판정은 바꾸지 않는다.
DELETE FROM user_memory_rule;
UPDATE user_memory SET rules_compiled_at = NULL WHERE rules_compiled_at IS NOT NULL;
