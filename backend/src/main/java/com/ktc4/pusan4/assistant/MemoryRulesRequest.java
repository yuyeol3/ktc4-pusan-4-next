package com.ktc4.pusan4.assistant;

import java.util.List;
import java.util.UUID;

/**
 * AI 서버 POST /memory/rules. 기억과 이번 업로드의 대기 질문 종류를 주고, 어느 기억을 어느 질문에 어떤 답으로 쓸지 받는다.
 * 금액과 거래 날짜는 보내지 않는다(QR-7). 가맹점 이름은 기억이 그 가맹점을 가리키는지 보는 데 쓴다.
 */
record MemoryRulesRequest(List<Memory> memories, List<QuestionKind> questions) {

    record Memory(UUID id, String fact, String quote) {
    }

    record QuestionKind(String code, String factType, String questionText, List<String> options,
                        List<Merchant> merchants) {
    }

    record Merchant(String merchantNorm, String merchantRaw) {
    }
}
