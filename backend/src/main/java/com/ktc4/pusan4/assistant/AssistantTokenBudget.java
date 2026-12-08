package com.ktc4.pusan4.assistant;

import com.ktc4.pusan4.shared.api.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;

/**
 * 비서가 하루(한국 시각)에 쓰는 LLM 토큰 한도. 사용자별 한도와 서비스 전체 한도를 둔다.
 * 턴 수 한도(AssistantRateLimiter)는 남용을 막고, 이 한도는 비용을 막는다. 한 턴의 토큰은 대화 길이와 도구 호출 수에 따라
 * 수천에서 수만까지 달라 턴 수만으로는 비용을 묶지 못한다.
 *
 * <p>턴을 시작하기 전에 이미 쓴 양만 본다. 한 턴이 얼마를 쓸지 미리 모르므로 한도를 마지막 한 턴만큼 넘을 수 있다.
 * AI 서버가 대화 기록을 잘라 한 턴의 크기를 묶는다(ai/assistant/agent.py HISTORY_CHARS).
 */
@Component
public class AssistantTokenBudget {

    private static final Logger log = LoggerFactory.getLogger(AssistantTokenBudget.class);
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final Duration KEY_TTL = Duration.ofDays(2);

    private final StringRedisTemplate redis;
    private final Clock clock;
    private final long perUser;
    private final long total;

    AssistantTokenBudget(
        StringRedisTemplate redis,
        Clock clock,
        @Value("${app.assistant.daily-tokens-per-user}") long perUser,
        @Value("${app.assistant.daily-tokens-total}") long total
    ) {
        this.redis = redis;
        this.clock = clock;
        this.perUser = perUser;
        this.total = total;
    }

    /** 오늘 한도를 다 썼으면 429 ASSISTANT_RATE_LIMITED(Retry-After 는 한국 자정까지), Redis 에 닿지 못하면 503. */
    void check(UUID userId) {
        Instant now = clock.instant();
        LocalDate today = now.atZone(KST).toLocalDate();
        try {
            if (used(userKey(userId, today)) >= perUser) {
                throw exhausted(now, today, "오늘 쓸 수 있는 비서 사용량을 다 썼습니다. 내일 다시 물어봐 주세요.");
            }
            if (used(totalKey(today)) >= total) {
                throw exhausted(now, today, "오늘은 비서 사용량이 많아 쉬고 있습니다. 내일 다시 물어봐 주세요.");
            }
        } catch (DataAccessException e) {
            throw AssistantErrors.unavailable();
        }
    }

    /** 턴이 쓴 토큰을 더한다. 받은 답을 Redis 오류로 버리지 않는다. */
    void record(UUID userId, long tokens) {
        if (tokens <= 0) {
            return;
        }
        LocalDate today = clock.instant().atZone(KST).toLocalDate();
        try {
            add(userKey(userId, today), tokens);
            add(totalKey(today), tokens);
        } catch (DataAccessException e) {
            log.warn("비서 토큰 사용량을 세지 못했다: {}", e.getMessage());
        }
    }

    private long used(String key) {
        String value = redis.opsForValue().get(key);
        return value == null ? 0 : Long.parseLong(value);
    }

    private void add(String key, long tokens) {
        Long after = redis.opsForValue().increment(key, tokens);
        if (after != null && after == tokens) {
            redis.expire(key, KEY_TTL);
        }
    }

    private static String userKey(UUID userId, LocalDate day) {
        return "assistant:tokens:user:" + userId + ":" + day;
    }

    private static String totalKey(LocalDate day) {
        return "assistant:tokens:all:" + day;
    }

    private static ApiException exhausted(Instant now, LocalDate today, String message) {
        HttpHeaders headers = new HttpHeaders();
        long untilMidnight = Duration.between(now, today.plusDays(1).atStartOfDay(KST).toInstant()).toSeconds();
        headers.set(HttpHeaders.RETRY_AFTER, String.valueOf(untilMidnight));
        return new ApiException(HttpStatus.TOO_MANY_REQUESTS, "ASSISTANT_RATE_LIMITED", message, headers);
    }
}
