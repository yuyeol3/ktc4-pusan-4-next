package com.ktc4.pusan4.transaction.api;

import com.ktc4.pusan4.transaction.domain.CategoryChangeResult;

public record TransactionCategoryResponse(int updatedCount, String merchantCategory, int judgedCount) {

    static TransactionCategoryResponse from(CategoryChangeResult result) {
        return new TransactionCategoryResponse(result.updatedCount(), result.merchantCategory(), result.judgedCount());
    }
}
