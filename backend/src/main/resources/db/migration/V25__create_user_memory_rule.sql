-- 기억을 저장·수정 시점에 질문 적용 규칙으로 컴파일해 둔다 (docs/agent-secretary.md 3.2).
-- 질문 화면을 열 때는 이 테이블만 읽어 코드로 매칭하므로 LLM 호출이 없다.
-- rules_compiled_at 은 이전 버전 코드와 호환되게 nullable 로 둔다(db/README.md).
-- NULL 이면 아직 컴파일하지 않은 기억(이전 버전 행 또는 일시 실패)이고, 값이 있으면 규칙이 0개여도 재호출하지 않는다.
ALTER TABLE user_memory
    ADD COLUMN rules_compiled_at timestamptz;

CREATE TABLE user_memory_rule (
    id uuid PRIMARY KEY,
    memory_id uuid NOT NULL REFERENCES user_memory(id) ON DELETE CASCADE,
    question_code varchar(64) NOT NULL,
    answer_value varchar(100) NOT NULL,
    merchant_keywords jsonb,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX user_memory_rule_memory_id_idx ON user_memory_rule (memory_id);
