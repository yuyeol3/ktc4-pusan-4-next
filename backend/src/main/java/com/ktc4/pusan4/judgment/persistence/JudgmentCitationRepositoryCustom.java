package com.ktc4.pusan4.judgment.persistence;

import java.util.List;
import java.util.Map;
import java.util.UUID;

interface JudgmentCitationRepositoryCustom {

    // insertAll 을 여러 판정에 한 문장으로 한다(run 묶음 판정). 참조하는 judgment 행을 먼저 flush 한다.
    void insertAll(Map<UUID, List<Long>> statuteVersionIdsByJudgmentId);
}
