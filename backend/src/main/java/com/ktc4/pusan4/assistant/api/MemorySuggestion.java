package com.ktc4.pusan4.assistant.api;

import com.ktc4.pusan4.judgment.domain.Question;
import com.ktc4.pusan4.judgment.domain.QuestionGroup;
import com.ktc4.pusan4.memory.domain.UserMemory;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.UUID;

/**
 * 기억 하나로 채운 답 묶음 (api.md 3.15). 화면은 줄마다 근거(quote)를 보이고, 넓은 근거(broad)는 체크를 비워 둔다.
 * 적용은 그룹마다 POST /question-responses { questionIds, answer: { value }, source: MEMORY, memoryId }.
 */
public record MemorySuggestion(
    UUID memoryId,
    String fact,
    @Schema(description = "사용자가 Really 에게 한 말 그대로. 화면에 근거로 보인다") String quote,
    String code,
    String questionText,
    String value,
    @Schema(description = "가맹점을 집지 않은 근거(예: 카페는 거의 다 미팅). 화면은 체크를 비운 채 보인다") boolean broad,
    int count,
    long totalAmount,
    List<Group> groups
) {

    public record Group(String groupKey, String factType, List<UUID> questionIds, String merchant, int count,
                        long totalAmount) {
    }

    public static MemorySuggestion of(UserMemory memory, String value, boolean broad, List<QuestionGroup> groups) {
        Question first = groups.getFirst().questions().getFirst();
        List<Group> items = groups.stream().map(group -> new Group(group.groupKey(), group.factType(), group.questionIds(),
            group.questions().getFirst().transaction().merchantRaw(), group.count(), group.totalAmount())).toList();
        return new MemorySuggestion(memory.id(), memory.fact(), memory.quote(), first.code(), first.questionText(), value,
            broad, items.stream().mapToInt(Group::count).sum(), items.stream().mapToLong(Group::totalAmount).sum(), items);
    }
}
