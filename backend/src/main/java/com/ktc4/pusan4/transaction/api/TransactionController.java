package com.ktc4.pusan4.transaction.api;

import com.ktc4.pusan4.judgment.domain.Verdict;
import com.ktc4.pusan4.shared.api.ErrorResponse;
import com.ktc4.pusan4.shared.api.PageResponse;
import com.ktc4.pusan4.shared.auth.CurrentUser;
import com.ktc4.pusan4.transaction.domain.TransactionFilter;
import com.ktc4.pusan4.transaction.domain.TransactionStats;
import com.ktc4.pusan4.transaction.persistence.ClassificationReviewService;
import com.ktc4.pusan4.transaction.persistence.TransactionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@Tag(name = "transactions", description = "거래 (api.md 3.4)")
@RestController
@RequestMapping("/transactions")
public class TransactionController {

    private final TransactionService transactionService;
    private final ClassificationReviewService reviewService;

    public TransactionController(TransactionService transactionService, ClassificationReviewService reviewService) {
        this.transactionService = transactionService;
        this.reviewService = reviewService;
    }

    @Operation(summary = "거래 목록",
        description = "정렬: approvedAt DESC, id DESC. 조건은 모두 AND. verdict 는 거래의 현재 판정 기준이다")
    @GetMapping
    public PageResponse<TransactionResponse> list(
        CurrentUser currentUser,
        @RequestParam(required = false) UUID batchId,
        @RequestParam(required = false) Integer year,
        @Parameter(description = "1~12. year 없이 주면 모든 해의 그 달")
        @RequestParam(required = false) @Min(1) @Max(12) Integer month,
        @Parameter(description = "effectiveStatus 기준") @RequestParam(required = false) SourceStatus status,
        @RequestParam(required = false) ClassificationStatus classificationStatus,
        @RequestParam(required = false) Verdict verdict,
        @RequestParam(defaultValue = "0") @Min(0) int page,
        @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size
    ) {
        TransactionFilter filter = new TransactionFilter(batchId, year, month, status, classificationStatus, verdict);
        return PageResponse.of(transactionService.list(currentUser.id(), filter, page, size)
            .map(TransactionResponse::from));
    }

    @Operation(summary = "거래 집계",
        description = "조건은 거래 목록과 같고 category·merchant(부분 일치)를 더한다. 조건에 맞는 거래 전체의 건수·합계, "
            + "금액 큰 거래 limit 건, groupBy(MERCHANT·CATEGORY)별 건수·합계를 order(AMOUNT·COUNT) 내림차순 limit 개 준다. "
            + "비서가 목록을 넘기며 세지 않게 하려는 것이다. api.md 3.4 거래 집계")
    @GetMapping("/stats")
    public TransactionStatsResponse stats(
        CurrentUser currentUser,
        @RequestParam(required = false) UUID batchId,
        @RequestParam(required = false) Integer year,
        @RequestParam(required = false) @Min(1) @Max(12) Integer month,
        @RequestParam(required = false) SourceStatus status,
        @RequestParam(required = false) Verdict verdict,
        @RequestParam(required = false) @Size(max = 100) String category,
        @RequestParam(required = false) @Size(max = 100) String merchant,
        @RequestParam(defaultValue = "MERCHANT") TransactionStats.GroupBy groupBy,
        @RequestParam(defaultValue = "AMOUNT") TransactionStats.Order order,
        @RequestParam(defaultValue = "10") @Min(1) @Max(50) int limit
    ) {
        TransactionFilter filter = new TransactionFilter(batchId, year, month, status, null, verdict);
        return TransactionStatsResponse.from(transactionService.stats(currentUser.id(), filter,
            blankToNull(category), blankToNull(merchant), groupBy, order, limit));
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    @Operation(summary = "거래 상세")
    @ApiResponse(responseCode = "404", description = "TRANSACTION_NOT_FOUND",
        content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @GetMapping("/{transactionId}")
    public TransactionResponse detail(CurrentUser currentUser, @PathVariable UUID transactionId) {
        return TransactionResponse.from(transactionService.get(currentUser.id(), transactionId));
    }

    @Operation(summary = "판정 대상에서 제외",
        description = "userInclusion = EXCLUDED. 새 Judgment revision 을 만들지 않는다")
    @ApiResponse(responseCode = "404", description = "TRANSACTION_NOT_FOUND",
        content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @PostMapping("/{transactionId}/exclude")
    public TransactionInclusionResponse exclude(CurrentUser currentUser, @PathVariable UUID transactionId) {
        return TransactionInclusionResponse.from(transactionService.exclude(currentUser.id(), transactionId));
    }

    @Operation(summary = "판정 대상에 포함",
        description = "userInclusion = INCLUDED. 새 Judgment revision 을 만들지 않는다. "
            + "미분류 거래면 대기 중인 분류 검토가 없을 때 새로 만든다")
    @ApiResponse(responseCode = "404", description = "TRANSACTION_NOT_FOUND",
        content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "409", description = "CANCELED_TRANSACTION_NOT_INCLUDABLE",
        content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @PostMapping("/{transactionId}/include")
    public TransactionInclusionResponse include(CurrentUser currentUser, @PathVariable UUID transactionId) {
        return TransactionInclusionResponse.from(transactionService.include(currentUser.id(), transactionId));
    }

    @Operation(summary = "거래 카테고리 수정",
        description = "거래의 merchantCategory 를 바꾸고, 완료된 판정 실행이 있으면 바뀐 판정 대상 거래만 묶어서 다시 판정한다"
            + "(origin CLASSIFICATION_REVIEW). applyToSameMerchant=true 이면 같은 업로드의 같은 가맹점(merchantNorm) "
            + "거래를 한 번에 바꾸고 개인 가맹점 사전에도 저장한다")
    @ApiResponse(responseCode = "404", description = "TRANSACTION_NOT_FOUND",
        content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "422", description = "INVALID_MERCHANT_CATEGORY, UNCLASSIFIED_CATEGORY_NOT_ALLOWED",
        content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @PutMapping("/{transactionId}/category")
    public TransactionCategoryResponse changeCategory(
        CurrentUser currentUser,
        @PathVariable UUID transactionId,
        @Valid @RequestBody TransactionCategoryRequest request
    ) {
        return TransactionCategoryResponse.from(reviewService.changeCategory(
            currentUser.id(), transactionId, request.merchantCategory(), request.applyToSameMerchant()));
    }
}
