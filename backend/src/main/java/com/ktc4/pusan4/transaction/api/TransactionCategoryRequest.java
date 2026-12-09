package com.ktc4.pusan4.transaction.api;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;

@Schema(description = "거래 카테고리 수정 요청 (api.md 3.4)")
public record TransactionCategoryRequest(
    @Schema(description = MerchantCategories.DESCRIPTION, example = "사무용품")
    @NotBlank String merchantCategory,
    @Schema(description = "true 이면 이 업로드의 같은 가맹점(merchantNorm) 거래 전부를 함께 바꾸고 개인 가맹점 사전에도 저장한다")
    boolean applyToSameMerchant
) {
}
