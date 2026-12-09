package com.ktc4.pusan4.bugreport;

import com.ktc4.pusan4.shared.api.ApiException;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class BugReportServiceTest {

    private static final Clock FIXED = Clock.fixed(Instant.parse("2026-12-09T04:00:00Z"), ZoneOffset.UTC);

    @Test
    void without_mail_account_report_is_unavailable_and_nothing_is_counted_or_sent() {
        // given: 로컬처럼 메일 계정이 없다. Redis 는 쓰지 않아야 해서 null 이다
        JavaMailSender mailSender = mock(JavaMailSender.class);
        BugReportService service = new BugReportService(null, mailSender, Runnable::run, Clock.systemUTC(), "", "");

        // when / then
        assertThatThrownBy(() -> service.report(UUID.randomUUID(), "버그", null, null, null))
            .isInstanceOfSatisfying(ApiException.class, error -> {
                assertThat(error.getStatus().value()).isEqualTo(503);
                assertThat(error.getCode()).isEqualTo("BUG_REPORT_UNAVAILABLE");
            });
        verifyNoInteractions(mailSender);
    }

    @Test
    void queue_rejection_does_not_throw_and_refunds_hourly_count() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.increment(anyString())).thenReturn(1L);
        when(ops.decrement(anyString())).thenReturn(0L);
        JavaMailSender mailSender = mock(JavaMailSender.class);
        TaskExecutor rejecting = task -> {
            throw new TaskRejectedException("full");
        };
        BugReportService service = new BugReportService(redis, mailSender, rejecting, FIXED, "team@example.com", "");

        service.report(UUID.randomUUID(), "버그 신고", null, null, null);

        verifyNoInteractions(mailSender);
        verify(ops).decrement(anyString());
        verify(redis).delete(anyString());
    }

    @Test
    void async_mail_failure_does_not_throw_and_refunds_hourly_count() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> ops = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        when(ops.increment(anyString())).thenReturn(2L);
        when(ops.decrement(anyString())).thenReturn(1L);
        JavaMailSender mailSender = mock(JavaMailSender.class);
        doThrow(new MailSendException("SMTP 오류")).when(mailSender).send(any(SimpleMailMessage.class));
        BugReportService service = new BugReportService(redis, mailSender, Runnable::run, FIXED, "team@example.com", "");

        service.report(UUID.randomUUID(), "버그 신고", null, null, null);

        verify(mailSender).send(any(SimpleMailMessage.class));
        verify(ops).decrement(anyString());
    }
}
