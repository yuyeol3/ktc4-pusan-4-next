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
    @Schema(description = "소명 대기 거래의 질문이 섞인 그룹들. 일괄 응답에서 빠지고 건마다 답한다") boolean awaiting
) {

    static QuestionSummaryResponse from(QuestionSummary summary) {
        return new QuestionSummaryResponse(summary.code(), summary.factType(), summary.questionText(), summary.options(),
            summary.merchant(), summary.groupCount(), summary.questionCount(), summary.totalAmount(),
            summary.awaiting());
    }

    public record Page(List<QuestionSummaryResponse> items) {
    }
}
