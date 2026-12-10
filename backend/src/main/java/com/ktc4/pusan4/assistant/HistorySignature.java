package com.ktc4.pusan4.assistant;

import com.ktc4.pusan4.assistant.api.ChatRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

/**
 * 대화 기록 서명 (agent-secretary.md 3.2 보안). 서버는 대화를 저장하지 않아(C-12) 브라우저가 기록을 다시 보낸다.
 * 답마다 (사용자, 세션, 그 턴의 사용자 말, 답)에 HMAC 을 붙여 돌려주고, 다음 턴에 기록이 서명과 맞는 문답 쌍인지 본다.
 * 기록을 잘라 보내야 하므로 앞쪽 문답을 빼는 것은 막지 않는다. 문답 쌍을 고치거나 지어내는 것을 막는다.
 * 키는 JWT 서명 키에서 용도를 나눠 만든다. 블루·그린이 같은 키를 쓰고, 비어 있으면 기동마다 새 키다(AuthConfiguration).
 */
@Component
class HistorySignature {

    private static final String ALGORITHM = "HmacSHA256";
    /** 화면은 기록을 이 길이로 잘라 보낸다(ChatRequest.Message). 잘린 답도 맞게 같은 길이로 서명한다 */
    static final int CONTENT_CHARS = 2_000;

    private final SecretKeySpec key;

    HistorySignature(@Value("${app.auth.jwt-secret}") String secret) {
        byte[] base = new byte[32];
        if (secret.isBlank()) {
            new SecureRandom().nextBytes(base);
        } else {
            base = secret.getBytes(StandardCharsets.UTF_8);
        }
        this.key = new SecretKeySpec(hmac(new SecretKeySpec(base, ALGORITHM), "assistant-history".getBytes(StandardCharsets.UTF_8)),
            ALGORITHM);
    }

    String sign(UUID userId, String sessionId, String message, String answer) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest(userId, sessionId, message, answer));
    }

    /** 기록이 (사용자 말, 서명된 답) 쌍으로만 되어 있고 서명이 모두 맞으면 true. 비었으면 true */
    boolean verifies(UUID userId, String sessionId, List<ChatRequest.Message> history) {
        if (history == null || history.isEmpty()) {
            return true;
        }
        if (history.size() % 2 != 0) {
            return false;
        }
        for (int i = 0; i < history.size(); i += 2) {
            ChatRequest.Message user = history.get(i);
            ChatRequest.Message answer = history.get(i + 1);
            if (!"user".equals(user.role()) || !"assistant".equals(answer.role()) || answer.sig() == null) {
                return false;
            }
            byte[] given;
            try {
                given = Base64.getUrlDecoder().decode(answer.sig());
            } catch (IllegalArgumentException e) {
                return false;
            }
            if (!MessageDigest.isEqual(given, digest(userId, sessionId, user.content(), answer.content()))) {
                return false;
            }
        }
        return true;
    }

    private byte[] digest(UUID userId, String sessionId, String message, String answer) {
        String shortAnswer = answer.length() > CONTENT_CHARS ? answer.substring(0, CONTENT_CHARS) : answer;
        // 길이를 앞에 붙여 이어 붙인다. 경계를 옮겨 다른 문답을 같은 서명으로 만들 수 없다
        byte[][] fields = {
            userId.toString().getBytes(StandardCharsets.UTF_8),
            (sessionId == null ? "" : sessionId).getBytes(StandardCharsets.UTF_8),
            message.getBytes(StandardCharsets.UTF_8),
            shortAnswer.getBytes(StandardCharsets.UTF_8)
        };
        int size = 0;
        for (byte[] field : fields) {
            size += Integer.BYTES + field.length;
        }
        ByteBuffer buffer = ByteBuffer.allocate(size);
        for (byte[] field : fields) {
            buffer.putInt(field.length).put(field);
        }
        return hmac(key, buffer.array());
    }

    private static byte[] hmac(SecretKeySpec key, byte[] data) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(key);
            return mac.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
