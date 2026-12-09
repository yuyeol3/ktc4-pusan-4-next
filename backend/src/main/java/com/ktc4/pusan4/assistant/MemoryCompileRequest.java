package com.ktc4.pusan4.assistant;

import java.util.List;
import java.util.UUID;

/**
 * AI 서버 POST /memory/compile. 기억을 저장·수정 시점에 규칙 카드의 고정 질문 정의와 대조해 적용 규칙으로 컴파일한다.
 * 거래·금액·날짜·가맹점 목록은 보내지 않는다(QR-7).
 */
record MemoryCompileRequest(List<Memory> memories, List<QuestionKind> questions) {

    record Memory(UUID id, String fact, String quote) {
    }

    record QuestionKind(String code, List<String> categories, String factType, String questionText, List<String> options) {
    }
}
