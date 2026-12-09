package com.ktc4.pusan4.integration;

import com.ktc4.pusan4.merchant.api.ClassificationReviewStatus;
import com.ktc4.pusan4.shared.api.ApiException;
import com.ktc4.pusan4.transaction.api.CardIssuer;
import com.ktc4.pusan4.transaction.api.SourceStatus;
import com.ktc4.pusan4.transaction.api.SourceType;
import com.ktc4.pusan4.transaction.domain.CategoryChangeResult;
import com.ktc4.pusan4.transaction.domain.ClassificationReviewGroup;
import com.ktc4.pusan4.transaction.domain.ClassificationReviewItem;
import com.ktc4.pusan4.transaction.domain.ClassificationReviewResult;
import com.ktc4.pusan4.transaction.domain.NewTransaction;
import com.ktc4.pusan4.transaction.domain.NewUploadBatch;
import com.ktc4.pusan4.transaction.persistence.ClassificationReviewService;
import com.ktc4.pusan4.transaction.persistence.UploadService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 분류 확인 목록 (api.md 3.5, docs/backend_api_plan.md B8). 테스트마다 사용자를 새로 만든다.
 * 「성진이네 본점」「ZQXW TRADING」은 사전·키워드에 없어 미분류로 들어온다.
 */
@SpringBootTest
@Testcontainers
class ClassificationReviewIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired
    private UploadService uploadService;

    @Autowired
    private ClassificationReviewService reviewService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void list_is_created_order_and_unresolved_ignores_status_and_page() {
        // given: 미분류 3건(하나는 이미 해결), 분류된 1건, 같은 사용자의 다른 batch, 남의 batch
        UUID userId = newUser();
        UUID batchId = upload(userId, "hash-list",
            tx("k-1", "2026-01-05", "성진이네 본점", 10_000L),
            tx("k-2", "2026-01-03", "ZQXW TRADING", 20_000L),
            tx("k-3", "2026-01-01", "성진이네 본점", 30_000L),
            tx("k-4", "2026-01-02", "스타벅스코리아 서면점", 40_000L));
        upload(userId, "hash-list-other", tx("k-5", "2026-02-01", "성진이네 본점", 50_000L));
        upload(newUser(), "hash-list-stranger", tx("k-1", "2026-01-05", "성진이네 본점", 60_000L));
        resolve(userId, "k-2");

        // when
        ClassificationReviewResult<ClassificationReviewItem> firstPage = reviewService.list(userId, batchId, null, 0, 2);

        // then: 요청은 업로드 순서, 미해소는 PENDING 2건 · 40,000원
        assertThat(firstPage.page().getTotalElements()).isEqualTo(3);
        assertThat(firstPage.page().getContent()).extracting(ClassificationReviewItem::transactionId)
            .containsExactly(idOf(userId, "k-1"), idOf(userId, "k-2"));
        assertThat(firstPage.unresolvedCount()).isEqualTo(2);
        assertThat(firstPage.unresolvedAmount()).isEqualTo(40_000L);

        ClassificationReviewResult<ClassificationReviewItem> resolved =
            reviewService.list(userId, batchId, ClassificationReviewStatus.RESOLVED, 0, 20);
        assertThat(resolved.page().getContent()).singleElement().satisfies(review -> {
            assertThat(review.transactionId()).isEqualTo(idOf(userId, "k-2"));
            assertThat(review.resolvedAt()).isNotNull();
        });
        assertThat(resolved.unresolvedCount()).isEqualTo(2);
        assertThat(resolved.unresolvedAmount()).isEqualTo(40_000L);

        ClassificationReviewResult<ClassificationReviewItem> allBatches = reviewService.list(userId, null, null, 0, 20);
        assertThat(allBatches.page().getTotalElements()).isEqualTo(4);
        assertThat(allBatches.unresolvedCount()).isEqualTo(3);
    }

    @Test
    void groups_merge_same_merchant_norm_and_page_by_group() {
        // given
        UUID userId = newUser();
        UUID batchId = upload(userId, "hash-group",
            tx("k-1", "2026-01-05", "성진이네 본점", 10_000L),
            tx("k-2", "2026-01-03", "ZQXW TRADING", 20_000L),
            tx("k-3", "2026-01-01", "성진이네 본점", 30_000L));

        // when
        ClassificationReviewResult<ClassificationReviewGroup> groups = reviewService.groups(userId, batchId, null, 0, 1);

        // then: 그룹 2개를 한 개씩 자른다. 첫 그룹의 거래는 승인일 오름차순이다
        assertThat(groups.page().getTotalElements()).isEqualTo(2);
        ClassificationReviewGroup first = groups.page().getContent().getFirst();
        assertThat(first.merchantNorm()).isEqualTo(normOf(userId, "k-1"));
        assertThat(first.groupKey()).isEqualTo("merchant:" + normOf(userId, "k-1"));
        assertThat(first.reviews()).extracting(ClassificationReviewItem::transactionId)
            .containsExactly(idOf(userId, "k-3"), idOf(userId, "k-1"));
        assertThat(first.totalAmount()).isEqualTo(40_000L);
        assertThat(groups.unresolvedCount()).isEqualTo(3);
        assertThat(groups.unresolvedAmount()).isEqualTo(60_000L);

        ClassificationReviewGroup second = reviewService.groups(userId, batchId, null, 1, 1).page().getContent().getFirst();
        assertThat(second.reviews()).extracting(ClassificationReviewItem::transactionId)
            .containsExactly(idOf(userId, "k-2"));
    }

    @Test
    void excluded_transaction_reviews_are_hidden_until_included_again() {
        // given: 미분류 3건 중 하나를 사용자가 제외했다
        UUID userId = newUser();
        UUID batchId = upload(userId, "hash-excluded",
            tx("k-1", "2026-01-05", "성진이네 본점", 10_000L),
            tx("k-2", "2026-01-03", "ZQXW TRADING", 20_000L),
            tx("k-3", "2026-01-01", "성진이네 본점", 30_000L));
        setInclusion(userId, "k-2", "EXCLUDED");

        // when
        ClassificationReviewResult<ClassificationReviewItem> inBatch = reviewService.list(userId, batchId, null, 0, 20);
        ClassificationReviewResult<ClassificationReviewItem> allBatches = reviewService.list(userId, null, null, 0, 20);

        // then: 목록과 미해소 집계 모두에서 빠진다. 검토 행은 지우지 않는다
        assertThat(inBatch.page().getContent()).extracting(ClassificationReviewItem::transactionId)
            .containsExactly(idOf(userId, "k-1"), idOf(userId, "k-3"));
        assertThat(inBatch.unresolvedCount()).isEqualTo(2);
        assertThat(inBatch.unresolvedAmount()).isEqualTo(40_000L);
        assertThat(allBatches.page().getTotalElements()).isEqualTo(2);
        assertThat(allBatches.unresolvedCount()).isEqualTo(2);

        // 다시 포함하면 돌아온다
        setInclusion(userId, "k-2", "INCLUDED");
        assertThat(reviewService.list(userId, batchId, null, 0, 20).unresolvedCount()).isEqualTo(3);
    }

    @Test
    void change_category_updates_single_or_same_merchant_transactions_and_skips_unchanged() {
        UUID userId = newUser();
        UUID otherUser = newUser();
        upload(userId, "hash-cat-change",
            tx("c-1", "2026-01-05", "스타벅스 센텀점", 5_000L),
            tx("c-2", "2026-01-06", "스타벅스 서면점", 6_000L),
            tx("c-3", "2026-01-07", "교보문고", 20_000L));
        UUID firstId = idOf(userId, "c-1");
        UUID secondId = idOf(userId, "c-2");
        UUID thirdId = idOf(userId, "c-3");

        // 1) 단건 변경: c-1 만 사무용품으로 바뀌고 c-2 와 개인 사전은 그대로다
        CategoryChangeResult single = reviewService.changeCategory(userId, firstId, "사무용품", false);
        assertThat(single).isEqualTo(new CategoryChangeResult(1, "사무용품", 0));
        assertThat(categoryOf(firstId)).isEqualTo("사무용품");
        assertThat(categoryOf(secondId)).isEqualTo("카페");
        assertThat(personalDictCount(userId, normOf(userId, "c-1"))).isZero();

        // 2) 같은 카테고리로 단건 재요청: 미변경 건은 건너뛴다(updatedCount=0)
        assertThat(reviewService.changeCategory(userId, firstId, "사무용품", false))
            .isEqualTo(new CategoryChangeResult(0, "사무용품", 0));

        // 3) 같은 가맹점 일괄 변경: 이미 사무용품인 c-1 은 건너뛰고 c-2(1건)만 바뀌며 개인 사전에 저장된다
        CategoryChangeResult bulk = reviewService.changeCategory(userId, firstId, "사무용품", true);
        assertThat(bulk).isEqualTo(new CategoryChangeResult(1, "사무용품", 0));
        assertThat(categoryOf(secondId)).isEqualTo("사무용품");
        assertThat(categoryOf(thirdId)).isEqualTo("도서");
        assertThat(personalDictCount(userId, normOf(userId, "c-1"))).isEqualTo(1);

        // 4) 남의 거래는 404, 미분류는 422
        assertThatThrownBy(() -> reviewService.changeCategory(otherUser, firstId, "카페", false))
            .isInstanceOf(ApiException.class)
            .extracting(e -> ((ApiException) e).getCode()).isEqualTo("TRANSACTION_NOT_FOUND");
        assertThatThrownBy(() -> reviewService.changeCategory(userId, firstId, "미분류", false))
            .isInstanceOf(ApiException.class)
            .extracting(e -> ((ApiException) e).getCode()).isEqualTo("UNCLASSIFIED_CATEGORY_NOT_ALLOWED");
    }

    private String categoryOf(UUID transactionId) {
        return jdbcTemplate.queryForObject(
            "select merchant_category from transaction where id = ?", String.class, transactionId);
    }

    private int personalDictCount(UUID userId, String merchantNorm) {
        Integer count = jdbcTemplate.queryForObject(
            "select count(*) from merchant_dict where user_id = ? and pattern = ?",
            Integer.class, userId, merchantNorm);
        return count == null ? 0 : count;
    }

    private void setInclusion(UUID userId, String naturalKey, String inclusion) {
        jdbcTemplate.update("update transaction set user_inclusion = ? where id = ?", inclusion, idOf(userId, naturalKey));
    }

    private void resolve(UUID userId, String naturalKey) {
        jdbcTemplate.update("""
            update classification_review
            set status = 'RESOLVED', selected_category = '기타', resolved_at = now()
            where transaction_id = ?
            """, idOf(userId, naturalKey));
    }

    private UUID idOf(UUID userId, String naturalKey) {
        return jdbcTemplate.queryForObject(
            "select id from transaction where user_id = ? and natural_key = ?", UUID.class, userId, naturalKey);
    }

    private String normOf(UUID userId, String naturalKey) {
        return jdbcTemplate.queryForObject(
            "select merchant_norm from transaction where user_id = ? and natural_key = ?", String.class,
            userId, naturalKey);
    }

    private UUID upload(UUID userId, String fileHash, NewTransaction... transactions) {
        return uploadService.upload(userId, "key-" + fileHash, new NewUploadBatch(SourceType.승인내역, CardIssuer.국민,
            LocalDate.parse("2025-01-01"), LocalDate.parse("2026-12-31"), fileHash, List.of(transactions))).id();
    }

    private UUID newUser() {
        UUID userId = UUID.randomUUID();
        jdbcTemplate.update("insert into app_user(id, email) values (?, ?)", userId, userId + "@example.com");
        return userId;
    }

    private static NewTransaction tx(String naturalKey, String approvedAt, String merchantRaw, long amount) {
        return new NewTransaction(LocalDate.parse(approvedAt), merchantRaw, amount, naturalKey,
            SourceStatus.JUDGEABLE, 0, null, null, null, null, null, false, false, null, null);
    }
}
