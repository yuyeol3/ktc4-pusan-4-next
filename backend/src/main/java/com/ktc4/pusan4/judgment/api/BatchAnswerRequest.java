package com.ktc4.pusan4.judgment.api;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

public record BatchAnswerRequest(
    @Schema(requiredMode = REQUIRED, description = "그룹마다 하나. 모두 한 Batch 여야 하고 같은 그룹을 두 번 담지 않는다")
    @NotEmpty @Size(max = MAX_ITEMS) List<@NotNull @Valid QuestionAnswerRequest> items
) {
    /** 질문이 1만 개인 업로드도 한 번에 담는다. 거래 단위 질문은 거래 하나가 그룹 하나다. */
    static final int MAX_ITEMS = 10_000;
}
