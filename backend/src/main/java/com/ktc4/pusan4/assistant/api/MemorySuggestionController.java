package com.ktc4.pusan4.assistant.api;

import com.ktc4.pusan4.assistant.MemorySuggestionService;
import com.ktc4.pusan4.shared.api.ErrorResponse;
import com.ktc4.pusan4.shared.auth.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@Tag(name = "memories", description = "Really 가 기억하는 사실 (api.md 3.15)")
@RestController
public class MemorySuggestionController {

    private final MemorySuggestionService suggestionService;

    public MemorySuggestionController(MemorySuggestionService suggestionService) {
        this.suggestionService = suggestionService;
    }

    @Operation(summary = "기억으로 채운 답",
        description = "이 Batch 의 PENDING 질문 중 기억을 근거로 답을 채울 수 있는 것. 소명 대기 질문은 뺀다. "
            + "읽기만 하고, 적용은 POST /question-responses 에 source=MEMORY, memoryId 로 한다. 기억이 없으면 빈 목록. "
            + "모델을 한 번 부르고 비서 하루 토큰에 센다")
    @ApiResponse(responseCode = "404", description = "BATCH_NOT_FOUND",
        content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "429", description = "ASSISTANT_RATE_LIMITED",
        content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @ApiResponse(responseCode = "503", description = "ASSISTANT_UNAVAILABLE",
        content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @GetMapping("/questions/memory-suggestions")
    public List<MemorySuggestion> suggest(CurrentUser currentUser, @RequestParam UUID batchId) {
        return suggestionService.suggest(currentUser.id(), batchId);
    }
}
