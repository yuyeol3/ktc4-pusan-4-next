package com.ktc4.pusan4.transaction.domain;

/**
 * 거래 카테고리 수정 결과 (api.md 3.4).
 *
 * @param updatedCount 실제로 카테고리가 바뀐 거래 수 (이미 같은 카테고리였으면 0)
 * @param merchantCategory 확정한 카테고리
 * @param judgedCount 완료된 판정 실행이 있어 재판정한 판정 대상 거래 수
 */
public record CategoryChangeResult(int updatedCount, String merchantCategory, int judgedCount) {
}
