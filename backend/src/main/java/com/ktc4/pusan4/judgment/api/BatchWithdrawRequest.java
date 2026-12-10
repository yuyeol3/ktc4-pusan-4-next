package com.ktc4.pusan4.judgment.api;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.REQUIRED;

public record BatchWithdrawRequest(
    @Schema(requiredMode = REQUIRED, description = "그룹마다 하나. 모두 한 Batch 여야 하고 같은 그룹을 두 번 담지 않는다")
    @NotEmpty @Size(max = BatchAnswerRequest.MAX_ITEMS) List<@NotNull @Valid QuestionWithdrawRequest> items
) {
}
