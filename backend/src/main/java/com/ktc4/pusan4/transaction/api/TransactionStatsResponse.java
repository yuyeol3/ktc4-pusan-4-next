package com.ktc4.pusan4.transaction.api;

import com.ktc4.pusan4.transaction.domain.TransactionStats;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

public record TransactionStatsResponse(
    @Schema(description = "조건에 맞는 거래 전체 건수") long count,
    @Schema(description = "조건에 맞는 거래 전체 금액 합") long sum,
    @Schema(description = "금액 큰 순 limit 건. 같으면 승인일 최근 순") List<TransactionResponse> top,
    @Schema(description = "groupBy 별 건수·합계. order 순 limit 개") List<Group> groups
) {

    public record Group(@Schema(description = "가맹점(merchantNorm) 또는 카테고리") String key, long count, long sum) {
    }

    static TransactionStatsResponse from(TransactionStats stats) {
        return new TransactionStatsResponse(stats.count(), stats.sum(),
            stats.top().stream().map(TransactionResponse::from).toList(),
            stats.groups().stream().map(group -> new Group(group.key(), group.count(), group.sum())).toList());
    }
}
