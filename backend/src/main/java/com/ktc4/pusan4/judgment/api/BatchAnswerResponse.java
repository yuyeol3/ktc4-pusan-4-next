package com.ktc4.pusan4.judgment.api;

import com.ktc4.pusan4.judgment.persistence.BatchAnswerResult;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.UUID;

public record BatchAnswerResponse(
    @Schema(description = "함께 처리한 형제 질문까지 센 수") int answeredCount,
    @Schema(description = "그룹마다 만든 UserFact ID") List<UUID> factIds,
    @Schema(description = "중복을 제거한 재판정 거래 수") int rejudgedTransactionCount
) {

    static BatchAnswerResponse from(BatchAnswerResult result) {
        return new BatchAnswerResponse(result.answeredCount(), result.factIds(), result.rejudgedTransactionCount());
    }
}
