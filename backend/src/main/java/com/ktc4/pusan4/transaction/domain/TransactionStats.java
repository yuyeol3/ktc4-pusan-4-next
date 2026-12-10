package com.ktc4.pusan4.transaction.domain;

import java.util.List;

/**
 * 거래 집계 (api.md 3.4 거래 집계). 조건에 맞는 거래 전체의 건수·합계, 금액이 큰 거래, 가맹점이나 카테고리별 묶음.
 * 비서가 목록을 페이지로 넘기며 세지 않고 「금액 큰 세 건」, 「불가가 많은 가맹점」에 답하게 하려는 것이다.
 */
public record TransactionStats(long count, long sum, List<TransactionDetail> top, List<Group> groups) {

    public record Group(String key, long count, long sum) {
    }

    /** 묶는 기준 */
    public enum GroupBy { MERCHANT, CATEGORY }

    /** 묶음 정렬. 둘 다 내림차순이다 */
    public enum Order { AMOUNT, COUNT }
}
