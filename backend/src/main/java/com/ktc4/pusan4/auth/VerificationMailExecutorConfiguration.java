package com.ktc4.pusan4.auth;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * 인증 메일을 응답 뒤에 보내는 전용 스레드 풀. 판정 run 풀과 따로 둬 메일이 판정 뒤에 밀리지 않게 한다.
 * SMTP 한 통이 몇 초 걸려(Gmail, 2026-12 로컬 측정 약 5초) 여럿이 한꺼번에 가입해도 기다리지 않게 스레드를 몇 개 둔다.
 * 대기열이 차면 EmailVerificationService 가 보내지 않고 하루 횟수를 돌려준다.
 * 서버가 종료될 때(배포) 대기열의 메일은 잠깐 마저 보내고, 못 보낸 메일은 사용자가 재발송 대기(60초) 뒤 다시 받는다.
 */
@Configuration
class VerificationMailExecutorConfiguration {

    @Bean
    ThreadPoolTaskExecutor verificationMailExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(4);
        executor.setMaxPoolSize(4);
        executor.setQueueCapacity(200);
        executor.setThreadNamePrefix("verification-mail-");
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(10);
        return executor;
    }
}
