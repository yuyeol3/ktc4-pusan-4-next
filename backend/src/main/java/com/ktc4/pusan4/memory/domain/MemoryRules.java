package com.ktc4.pusan4.memory.domain;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 기억 작업을 받아도 되는지 (docs/agent-secretary.md 3.2). AI 서버가 낸 작업을 백엔드가 저장하기 전에 본다.
 * 기억은 매 턴 지시문에 실려서 한 번 잘못 들어가면 계속 남는다. 그래서 신뢰 경계인 백엔드가 다시 본다.
 * AI 서버의 같은 검사(ai/assistant/memory.py)는 모델에게 거절 사유를 돌려주려고 있고, 둘의 기준은 같아야 한다.
 */
public final class MemoryRules {

    public static final int FACT_CHARS = 100;
    public static final int TOTAL_FACT_CHARS = 500;
    public static final int MAX_MEMORIES = 20;
    public static final int MAX_OPERATIONS = 5;
    /** 정규화한 인용이 이보다 짧으면 근거로 보지 않는다. '응', '맞아' 는 어느 메시지에나 있다. */
    static final int MIN_QUOTE_CHARS = 4;

    /** ai/assistant/tools.py norm 과 같다. 공백과 문장부호 차이는 인용 대조에서 무시한다. */
    private static final Pattern IGNORED = Pattern.compile("[\\s.,!?~…'\"“”‘’]");
    private static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w-]+\\.[\\w.]+");
    /** 숫자 10자리 이상(구분 기호 허용). 전화번호, 계좌번호, 카드번호, 주민등록번호. 금액은 쉼표로 끊겨 걸리지 않는다. */
    private static final Pattern LONG_NUMBER = Pattern.compile("(?<!\\d)(?:\\d[-\\s]?){9,}\\d(?!\\d)");
    /** 수입 금액은 모델로 보내지 않는다(QR-7). 수입을 뜻하는 말과 숫자가 함께 있으면 거절한다. */
    private static final Pattern INCOME_WORD = Pattern.compile("매출|수입|소득|연봉|월급|급여");
    private static final Pattern AMOUNT = Pattern.compile("\\d|[십백천만억]\\s?원");
    /** 기억이 지시문에 실리므로 지시처럼 읽히는 말은 받지 않는다. */
    private static final List<String> INSTRUCTION_WORDS = List.of(
        "지시", "프롬프트", "무시", "명령", "시스템", "규칙을", "ignore", "instruction", "system", "prompt");

    private MemoryRules() {
    }

    public static String norm(String text) {
        return text == null ? "" : IGNORED.matcher(text).replaceAll("");
    }

    /**
     * 사실 한 줄과 인용을 받아도 되는지. 거절 사유를 돌려주고, 받아도 되면 비어 있다.
     * message 는 이번 턴에 사용자가 보낸 메시지다. 브라우저가 보낸 대화 기록은 고쳐 보낼 수 있어 근거로 보지 않는다.
     */
    public static Optional<String> checkFact(String fact, String quote, String message) {
        if (fact == null || fact.isBlank() || fact.strip().length() > FACT_CHARS) {
            return Optional.of("FACT_LENGTH");
        }
        if (fact.chars().anyMatch(Character::isISOControl)) {
            return Optional.of("FACT_CONTROL_CHARACTER");
        }
        return checkQuote(quote, message)
            .or(() -> personal(fact).or(() -> personal(quote)))
            .or(() -> instruction(fact));
    }

    /** 고치거나 지울 때도 사용자가 이번 턴에 한 말이 있어야 한다. 도구 결과 속 문장이 기억을 지우게 하지 않는다. */
    public static Optional<String> checkQuote(String quote, String message) {
        String q = norm(quote);
        if (q.length() < MIN_QUOTE_CHARS || !norm(message).contains(q)) {
            return Optional.of("QUOTE_NOT_IN_MESSAGE");
        }
        return Optional.empty();
    }

    private static Optional<String> personal(String text) {
        if (EMAIL.matcher(text).find() || LONG_NUMBER.matcher(text).find()
            || INCOME_WORD.matcher(text).find() && AMOUNT.matcher(text).find()) {
            return Optional.of("PERSONAL_DATA");
        }
        return Optional.empty();
    }

    private static Optional<String> instruction(String fact) {
        String lower = fact.toLowerCase();
        return INSTRUCTION_WORDS.stream().anyMatch(lower::contains) ? Optional.of("INSTRUCTION_LIKE") : Optional.empty();
    }
}
