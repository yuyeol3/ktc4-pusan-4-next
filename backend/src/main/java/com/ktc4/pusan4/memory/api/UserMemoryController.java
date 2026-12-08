package com.ktc4.pusan4.memory.api;

import com.ktc4.pusan4.memory.domain.UserMemory;
import com.ktc4.pusan4.memory.persistence.UserMemoryService;
import com.ktc4.pusan4.shared.api.ErrorResponse;
import com.ktc4.pusan4.shared.auth.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/**
 * Really 의 기억 (api.md 3.15, docs/agent-secretary.md 3.2). 만들고 고치는 API 는 없다.
 * 기억은 대화에서만 생기고, 백엔드가 그 턴의 사용자 메시지와 대조해 저장한다(비서 대화 중계).
 */
@Tag(name = "memories", description = "Really 가 기억하는 사실 (api.md 3.15)")
@RestController
@RequestMapping("/users/me/memories")
public class UserMemoryController {

    private final UserMemoryService memoryService;

    public UserMemoryController(UserMemoryService memoryService) {
        this.memoryService = memoryService;
    }

    @Operation(summary = "기억 목록", description = "본인 기억 전부, 넣은 순서. 페이지네이션 없음")
    @GetMapping
    public List<UserMemory> list(CurrentUser currentUser) {
        return memoryService.list(currentUser.id());
    }

    @Operation(summary = "기억 지우기", description = "행을 지운다. 이 기억을 근거로 이미 한 답의 근거 문장은 답에 남는다")
    @ApiResponse(responseCode = "404", description = "MEMORY_NOT_FOUND — 없거나 남의 기억",
        content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    @DeleteMapping("/{memoryId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(CurrentUser currentUser, @PathVariable UUID memoryId) {
        memoryService.delete(currentUser.id(), memoryId);
    }
}
