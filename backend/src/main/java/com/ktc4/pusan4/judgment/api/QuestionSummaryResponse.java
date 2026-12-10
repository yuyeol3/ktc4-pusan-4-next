package com.ktc4.pusan4.judgment.api;

import com.ktc4.pusan4.judgment.domain.QuestionSummary;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

public record QuestionSummaryResponse(
    @Schema(description = "RuleCard 질문 코드") String code,
    String factType,
    String questionText,
    List<String> options,
    @Schema(description = "가맹점(merchantNorm)") String merchant,
    @Schema(description = "질문 그룹 수") int groupCount,
    @Schema(description = "질문 수") int questionCount,
    @Schema(description = "질문이 걸린 거래 금액 합") long totalAmount,
    @Schema(description = "소명 대기 거래의 질문이 섞인 그룹들. confirmingValues 밖의 답은 건마다 받는다") boolean awaiting,
    @Schema(description = "awaiting 이어도 한꺼번에 답할 수 있는 값. 불가 추정을 확정하는 답(예: 주말 식사 개인)이다. "
        + "awaiting 이 아니면 빈 목록") List<String> confirmingValues
) {

    static QuestionSummaryResponse from(QuestionSummary summary) {
        return new QuestionSummaryResponse(summary.code(), summary.factType(), summary.questionText(), summary.options(),
            summary.merchant(), summary.groupCount(), summary.questionCount(), summary.totalAmount(),
            summary.awaiting(), summary.confirmingValues());
    }

    public record Page(List<QuestionSummaryResponse> items) {
    }
}
