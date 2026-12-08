package com.ktc4.pusan4.judgment.persistence;

import com.ktc4.pusan4.judgment.domain.AnswerSource;

import java.util.List;
import java.util.UUID;

/**
 * 묶음 응답의 한 그룹 (api.md 3.10 묶음 응답).
 *
 * @param evidence source 가 MEMORY 일 때 서버가 기억에서 읽은 근거 문장
 */
public record BatchAnswer(List<UUID> questionIds, String value, AnswerSource source, String evidence) {
}
