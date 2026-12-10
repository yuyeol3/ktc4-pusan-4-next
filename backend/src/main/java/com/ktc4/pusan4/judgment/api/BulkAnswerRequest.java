package com.ktc4.pusan4.judgment.api;

import com.ktc4.pusan4.judgment.domain.AnswerSource;
import com.ktc4.pusan4.judgment.domain.QuestionScope;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import org.springframework.format.annotation.DateTimeFormat;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

public record BulkAnswerRequest(
    @Schema(requiredMode = REQUIRED, description = "이 Batch 의 PENDING Question 만 대상") @NotNull UUID batchId,
    @Schema(requiredMode = REQUIRED, description = "RuleCard question.fact_type 값", example = "용도") @NotBlank String factType,
    @Schema(requiredMode = REQUIRED) @NotNull @Valid QuestionAnswer answer,
    @Schema(description = "있으면 이 가맹점(merchantNorm)의 그룹만 답한다. source=ASSISTANT 와 함께 쓴다")
    @Size(min = 1, max = 100) List<@NotBlank String> merchants,
    @Schema(description = "없으면 BULK. 가맹점을 집은 비서 카드만 ASSISTANT 를 쓴다") AnswerSource source,
    @Schema(description = "있으면 거래가 모두 이 범위 안인 그룹만 답한다") @Valid Scope scope
) {

    /** 요일·기간·금액 범위. 비운 조건은 보지 않는다(api.md 3.11). */
    public record Scope(
        @Schema(description = "WEEKEND(토·일) 또는 WEEKDAY") QuestionScope.Days days,
        @Schema(description = "승인일 이후(포함)") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
        @Schema(description = "승인일 이전(포함)") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
        @Schema(description = "금액 이상") @PositiveOrZero Long minAmount,
        @Schema(description = "금액 이하") @PositiveOrZero Long maxAmount
    ) {

        public QuestionScope toDomain() {
            return new QuestionScope(days, from, to, minAmount, maxAmount);
        }
    }
}
