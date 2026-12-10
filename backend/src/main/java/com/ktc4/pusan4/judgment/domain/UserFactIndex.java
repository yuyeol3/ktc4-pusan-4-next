package com.ktc4.pusan4.judgment.domain;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 거래별 판정에서 {@link UserFact} 를 O(1) 로 찾기 위한 인덱스.
 * 한 번의 실행/재판정 동안 같은 배치의 사실 목록으로 한 번만 만든다.
 */
public final class UserFactIndex {

    private static final UserFactIndex EMPTY = new UserFactIndex(Map.of());

    private final Map<Key, List<UserFact>> byKey;

    private UserFactIndex(Map<Key, List<UserFact>> byKey) {
        this.byKey = byKey;
    }

    public static UserFactIndex of(List<UserFact> facts) {
        if (facts.isEmpty()) {
            return EMPTY;
        }
        Map<Key, List<UserFact>> grouped = new HashMap<>(facts.size() * 4 / 3 + 1);
        for (UserFact fact : facts) {
            grouped.computeIfAbsent(new Key(fact.scopeKey(), fact.factType()), ignored -> new ArrayList<>(1))
                .add(fact);
        }
        return new UserFactIndex(grouped);
    }

    List<UserFact> find(String scopeKey, String factType) {
        return byKey.getOrDefault(new Key(scopeKey, factType), List.of());
    }

    private record Key(String scopeKey, String factType) {
    }
}
