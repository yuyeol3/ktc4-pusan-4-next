package com.ktc4.pusan4.transaction.persistence;

import com.ktc4.pusan4.judgment.persistence.TransactionRecordEntity;
import com.ktc4.pusan4.transaction.domain.TransactionFilter;
import com.ktc4.pusan4.transaction.domain.TransactionStats;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.util.UUID;

/**
 * 거래 목록 조회 (api.md 3.4). 조건이 여섯 개이고 대부분 비어서 오므로 구현은 주어진 조건만 붙인 SQL 을 만든다.
 */
interface TransactionQueryRepository {

    /** 정렬: approvedAt DESC, id DESC. 남의 거래는 섞이지 않는다. */
    Page<TransactionRecordEntity> findPage(UUID userId, TransactionFilter filter, Pageable pageable);

    /**
     * 조건에 맞는 거래 전체의 집계. category·merchant 는 부분 일치(대소문자 무시)다. merchant 는 정규화 이름과 원문 둘 다 본다.
     * top 은 금액 큰 순, 묶음은 order 순으로 limit 개다.
     */
    TransactionStats stats(UUID userId, TransactionFilter filter, String category, String merchant,
                           TransactionStats.GroupBy groupBy, TransactionStats.Order order, int limit);
}
