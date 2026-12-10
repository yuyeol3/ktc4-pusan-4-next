package com.ktc4.pusan4.judgment.api;

import com.ktc4.pusan4.judgment.domain.AnswerSource;
import com.ktc4.pusan4.judgment.domain.PendingTotal;
import com.ktc4.pusan4.judgment.domain.QuestionGroup;
import com.ktc4.pusan4.judgment.domain.QuestionScope;
import com.ktc4.pusan4.judgment.domain.QuestionSummary;
import com.ktc4.pusan4.judgment.domain.QuestionStatus;
import com.ktc4.pusan4.judgment.domain.RuleSet;
import com.ktc4.pusan4.judgment.persistence.BatchAnswer;
import com.ktc4.pusan4.judgment.persistence.QuestionAnswerService;
import com.ktc4.pusan4.judgment.persistence.QuestionQueryService;
import com.ktc4.pusan4.judgment.persistence.QuestionSuggestionService;
import com.ktc4.pusan4.memory.persistence.UserMemoryService;
import com.ktc4.pusan4.shared.api.ApiException;
import com.ktc4.pusan4.shared.api.ErrorResponse;
import com.ktc4.pusan4.shared.api.PageResponse;
import com.ktc4.pusan4.shared.auth.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Tag(name = "questions", description = "룰엔진 확인 질문 (api.md 3.9~3.12). 사용자가 질문을 직접 취소하는 API 는 없다. "
    + "답을 거두는 것은 POST /question-responses/withdraw 다")
@RestController
public class QuestionController {

    private final QuestionQueryService queryService;
    private final QuestionAnswerService answerService;
    private final QuestionSuggestionService suggestionService;
    private final UserMemoryService memoryService;
    private final RuleSet rules;

    public QuestionController(
        QuestionQueryService queryService,
        QuestionAnswerService answerService,
        QuestionSuggestionService suggestionService,
        UserMemoryService memoryService,
        RuleSet rules
    ) {
        this.queryService = queryService;
        this.answerService = answerService;
        this.suggestionService = suggestionService;
        this.memoryService = memoryService;
        this.rules = rules;
    }

    @Operation(summary = "지난번 답",
        description = "이 Batch 의 PENDING 질문 그룹마다 같은 사용자의 다른 업로드에서 한 답을 등급(A 이어받기, B 이력만, "
            + "C 띄우지 않음)과 함께 준다. 읽기만 하고, 적용은 POST /question-responses 로 한다. 규칙은 api.md 3.14")
    @ApiResponse(responseCode = "404", description = "BATCH_NOT_FOUND",
        content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @GetMapping("/questions/suggestions")
    public QuestionSuggestionResponse.Page suggestions(CurrentUser currentUser, @RequestParam UUID batchId) {
        return new QuestionSuggestionResponse.Page(suggestionService.suggest(currentUser.id(), batchId).stream()
            .map(QuestionSuggestionResponse::from)
            .toList());
    }

    @Operation(summary = "룰엔진 확인 질문 목록",
        description = "정렬: createdAt ASC, id ASC. runId 는 조회 기준으로 쓰지 않는다. "
            + "grouped=true 이면 항목이 그룹 형태로 바뀌고, 그룹은 count DESC, totalAmount DESC, 그룹 첫 질문 id ASC 순이다. "
            + "지금 판정 대상이 아닌 거래의 질문은 목록과 미해소 집계에서 뺀다")
    @ApiResponse(responseCode = "200", description = "grouped 값에 따라 두 형태 중 하나",
        content = @Content(schema = @Schema(oneOf = {QuestionPage.class, QuestionGroupPage.class})))
    @GetMapping("/questions")
    public Object list(
        CurrentUser currentUser,
        @RequestParam(required = false) UUID batchId,
        @RequestParam(required = false) UUID transactionId,
        @RequestParam(required = false) QuestionStatus status,
        @RequestParam(defaultValue = "false") boolean grouped,
        @RequestParam(defaultValue = "0") @Min(0) int page,
        @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size
    ) {
        // 미해소 집계는 status·grouped·page 를 적용하기 전 목록으로 센다 (api.md 3.9)
        PendingTotal pending = queryService.unresolved(currentUser.id(), batchId, transactionId);
        Unresolved unresolved = new Unresolved(pending.count(), pending.amount());
        if (grouped) {
            PageResponse<QuestionGroupResponse> groups = PageResponse.of(
                queryService.groupPage(currentUser.id(), batchId, transactionId, status, page, size)
                    .map(group -> QuestionGroupResponse.from(group, rules)));
            return new QuestionGroupPage(groups.items(), unresolved, groups.page());
        }
        PageResponse<QuestionResponse> items = PageResponse.of(
            queryService.page(currentUser.id(), batchId, transactionId, status, page, size).map(QuestionResponse::from));
        return new QuestionPage(items.items(), unresolved, items.page());
    }

    @Operation(summary = "확인 질문 응답 및 부분 재판정",
        description = "PENDING 은 최초 답변, ANSWERED 는 정정(UserFact 새 version). 새 JudgmentRun 은 만들지 않는다. "
            + "같은 Batch·groupKey·factType 의 CANCELED 가 아닌 질문을 모두 같은 UserFact 로 바꾸고 재판정 대상에 넣는다. "
            + "가맹점 단위 질문이면 같은 Batch 의 그 가맹점 거래 중 판정 대상이면서 판정한 적이 있는 거래도 재판정한다. "
            + "answeredCount 는 함께 처리된 수까지 센다. 처리 순서는 api.md 3.10")
    @ApiResponse(responseCode = "404", description = "QUESTION_NOT_FOUND, MEMORY_NOT_FOUND",
        content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "409", description = "QUESTION_NOT_ANSWERABLE, QUESTION_GROUP_MISMATCH",
        content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "422", description = "INVALID_ANSWER_VALUE, QUESTIONS_FROM_DIFFERENT_BATCHES",
        content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @PostMapping("/question-responses")
    public QuestionAnswerResponse answer(CurrentUser currentUser, @Valid @RequestBody QuestionAnswerRequest request) {
        AnswerSource source = request.source() == null ? AnswerSource.USER : request.source();
        if ((source == AnswerSource.MEMORY) != (request.memoryId() != null)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "요청 값이 올바르지 않습니다.");
        }
        // 근거 문장은 화면이 보낸 글이 아니라 본인 기억에서 읽는다. 남의 기억이면 404 MEMORY_NOT_FOUND 다.
        String evidence = source == AnswerSource.MEMORY ? memoryService.quoteOf(currentUser.id(), request.memoryId()) : null;
        return QuestionAnswerResponse.from(
            answerService.answer(currentUser.id(), request.questionIds(), request.answer().value(), source, evidence)
        );
    }

    @Operation(summary = "답 취소 및 부분 재판정",
        description = "같은 Batch·groupKey·factType 의 ANSWERED 질문을 모두 PENDING 으로 돌리고, 취소를 UserFact 새 version 으로 "
            + "남긴 뒤 응답과 같은 거래를 재판정한다. 재판정한 revision 은 같은 질문을 새 id 로 다시 묻고, 돌려 둔 질문은 "
            + "재판정이 CANCELED 로 바꾼다. 답한 질문이 없으면 withdrawnCount = 0 (에러 아님). api.md 3.10 답 취소")
    @ApiResponse(responseCode = "404", description = "QUESTION_NOT_FOUND",
        content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "409", description = "QUESTION_NOT_ANSWERABLE, QUESTION_GROUP_MISMATCH",
        content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "422", description = "QUESTIONS_FROM_DIFFERENT_BATCHES",
        content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @PostMapping("/question-responses/withdraw")
    public QuestionWithdrawResponse withdraw(
        CurrentUser currentUser, @Valid @RequestBody QuestionWithdrawRequest request
    ) {
        return QuestionWithdrawResponse.from(answerService.withdraw(currentUser.id(), request.questionIds()));
    }

    @Operation(summary = "여러 질문 그룹 묶음 답 취소",
        description = "항목마다 POST /question-responses/withdraw 와 같은 규칙으로 답을 거두되, 한 트랜잭션에서 모두 기록하고 "
            + "영향받는 거래를 한 번씩만 재판정한다. 하나라도 맞지 않으면 아무것도 바꾸지 않는다. api.md 3.10 묶음 답 취소")
    @ApiResponse(responseCode = "404", description = "QUESTION_NOT_FOUND",
        content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "409", description = "QUESTION_NOT_ANSWERABLE, QUESTION_GROUP_MISMATCH",
        content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "422", description = "QUESTIONS_FROM_DIFFERENT_BATCHES",
        content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @PostMapping("/question-responses/withdraw/batch")
    public QuestionWithdrawResponse withdrawAll(
        CurrentUser currentUser, @Valid @RequestBody BatchWithdrawRequest request
    ) {
        return QuestionWithdrawResponse.from(answerService.withdrawAll(
            currentUser.id(),
            request.items().stream().map(QuestionWithdrawRequest::questionIds).toList()
        ));
    }

    @Operation(summary = "미해소 질문 일괄 응답",
        description = "batchId·PENDING·factType 이 모두 일치하는 질문을 한 번에 닫는다. 소명 대기 거래의 질문이 섞인 "
            + "그룹은 빼고 excludedCount 로 센다. 대상 중 하나라도 answer.value 를 허용하지 않으면 아무것도 바꾸지 않는다. "
            + "그룹(groupKey)마다 UserFact 를 만들고 영향받는 거래는 한 번씩만 재판정한다. "
            + "Batch 의 질문 이력에 없는 factType 이면 UNKNOWN_FACT_TYPE, 이력이 있는데 대상이 0건이면 answeredCount = 0 (에러 아님)")
    @ApiResponse(responseCode = "404", description = "BATCH_NOT_FOUND",
        content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "422", description = "INVALID_ANSWER_VALUE, UNKNOWN_FACT_TYPE",
        content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @PostMapping("/questions/bulk-answer")
    public BulkAnswerResponse bulkAnswer(CurrentUser currentUser, @Valid @RequestBody BulkAnswerRequest request) {
        // 가맹점을 집은 답은 사용자가 그 가맹점을 말한 비서 카드에서만 온다. 출처와 범위는 함께 다닌다
        if ((request.merchants() != null) != (request.source() == AnswerSource.ASSISTANT)
            || (request.source() != null && request.source() != AnswerSource.ASSISTANT)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "요청 값이 올바르지 않습니다.");
        }
        return BulkAnswerResponse.from(answerService.bulkAnswer(currentUser.id(), request.batchId(), request.factType(),
            request.answer().value(), request.merchants() == null ? null : Set.copyOf(request.merchants()),
            request.scope() == null ? QuestionScope.ALL : request.scope().toDomain()));
    }

    @Operation(summary = "여러 질문 그룹 묶음 응답",
        description = "항목마다 POST /question-responses 와 같은 규칙으로 답하되, 한 트랜잭션에서 모두 기록하고 영향받는 거래를 "
            + "한 번씩만 재판정한다. 하나라도 맞지 않으면 아무것도 바꾸지 않는다. 모두 한 Batch 여야 하고 같은 그룹을 두 번 담지 않는다. "
            + "api.md 3.10 묶음 응답")
    @ApiResponse(responseCode = "404", description = "QUESTION_NOT_FOUND, MEMORY_NOT_FOUND",
        content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "409", description = "QUESTION_NOT_ANSWERABLE, QUESTION_GROUP_MISMATCH",
        content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "422", description = "INVALID_ANSWER_VALUE, QUESTIONS_FROM_DIFFERENT_BATCHES",
        content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @PostMapping("/question-responses/batch")
    public BatchAnswerResponse answerAll(CurrentUser currentUser, @Valid @RequestBody BatchAnswerRequest request) {
        Map<UUID, String> quotes = new HashMap<>();
        List<BatchAnswer> answers = request.items().stream().map(item -> {
            AnswerSource source = item.source() == null ? AnswerSource.USER : item.source();
            if ((source == AnswerSource.MEMORY) != (item.memoryId() != null)) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "요청 값이 올바르지 않습니다.");
            }
            String evidence = source == AnswerSource.MEMORY
                ? quotes.computeIfAbsent(item.memoryId(), id -> memoryService.quoteOf(currentUser.id(), id)) : null;
            return new BatchAnswer(item.questionIds(), item.answer().value(), source, evidence);
        }).toList();
        return BatchAnswerResponse.from(answerService.answerAll(currentUser.id(), answers));
    }

    @Operation(summary = "남은 질문 집계",
        description = "이 Batch 의 PENDING 질문을 질문 코드, 가맹점(merchantNorm), 소명 대기 여부별로 센다. 건수가 많은 순. "
            + "비서가 페이지를 넘기지 않고 묶어서 묻는 데 쓴다. 남의 Batch 면 빈 목록이다. "
            + "범위(days·from·to·minAmount·maxAmount)를 주면 거래가 모두 범위 안인 그룹만 센다(일괄 응답의 scope 와 같다). "
            + "api.md 3.9 질문 집계")
    @GetMapping("/questions/summary")
    public QuestionSummaryResponse.Page summary(
        CurrentUser currentUser,
        @RequestParam UUID batchId,
        @ParameterObject @Valid BulkAnswerRequest.Scope scope
    ) {
        QuestionScope range = scope == null ? QuestionScope.ALL : scope.toDomain();
        return new QuestionSummaryResponse.Page(QuestionSummary.of(
                QuestionGroup.group(queryService.findPending(currentUser.id(), batchId)).stream()
                    .filter(range::covers).toList(), rules).stream()
            .map(QuestionSummaryResponse::from)
            .toList());
    }
}
