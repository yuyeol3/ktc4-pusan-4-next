-- Really 의 기억 (docs/agent-secretary.md 3.2). 대화에서 사용자가 밝힌 경비·사업 사실을 Really 가 한 줄로 정리해 둔다.
-- 다음 대화의 지시문에 실리고, 질문을 미리 채우는 근거가 된다. 사용자 소유라 탈퇴하면 함께 지운다.
-- quote 는 사용자가 한 말 그대로다. 백엔드가 그 턴에 받은 사용자 메시지에 있는지 보고 저장한다(브라우저가 보낸 대화 기록은 보지 않는다).
CREATE TABLE user_memory (
    id uuid PRIMARY KEY,
    user_id uuid NOT NULL REFERENCES app_user(id) ON DELETE CASCADE,
    fact varchar(100) NOT NULL,
    quote varchar(1000) NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX user_memory_user_id_idx ON user_memory (user_id);

-- 기억을 근거로 한 답(MEMORY). evidence 는 그때 근거로 쓴 사용자의 말을 복사해 둔다.
-- 기억을 고치거나 지워도 이미 한 답의 근거는 남는다. 답은 업로드 범위라 기억 행과 외래키로 잇지 않는다(C-6).
ALTER TABLE user_fact
    DROP CONSTRAINT user_fact_source_check,
    ADD CONSTRAINT user_fact_source_check CHECK (source IN ('USER', 'ASSISTANT', 'PREVIOUS_ANSWER', 'BULK', 'MEMORY')),
    ADD COLUMN evidence varchar(1000),
    ADD CONSTRAINT user_fact_evidence_check CHECK ((source = 'MEMORY') = (evidence IS NOT NULL));
