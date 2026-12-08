package com.ktc4.pusan4.judgment.persistence;

import java.util.List;
import java.util.UUID;

/**
 * 묶음 응답 결과 (api.md 3.10 묶음 응답).
 *
 * @param answeredCount            함께 처리한 형제 질문까지 센 수
 * @param factIds                  그룹마다 만든 UserFact
 * @param rejudgedTransactionCount 중복을 뺀 재판정 거래 수
 */
public record BatchAnswerResult(int answeredCount, List<UUID> factIds, int rejudgedTransactionCount) {
}
