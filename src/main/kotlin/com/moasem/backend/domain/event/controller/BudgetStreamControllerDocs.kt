package com.moasem.backend.domain.event.controller

import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter
import io.swagger.v3.oas.annotations.responses.ApiResponse as SwaggerResponse

@Tag(name = "Event", description = "행사 생성·조회·예산 관리")
interface BudgetStreamControllerDocs {

    @Operation(
        summary = "행사 예산 실시간 스트림",
        description = """
            Server-Sent Events로 행사 예산을 실시간으로 받는다. 응답은 `text/event-stream`이다.

            연결 직후 현재 예산을 `budget` 이벤트로 한 번 보내고, 이후 지출 신청·수정·승인·반려,
            추가 예산 등록, 행사 마감이 커밋될 때마다 최신 예산 전체를 다시 보낸다(변화량이 아닌 스냅샷).
            `change`에 무엇이 바뀌었는지가 담긴다. 15초마다 `:ping` 주석이 와 연결을 유지한다.

            30분 뒤 서버가 연결을 끝낸다. 클라이언트는 끊기면 다시 연결한다.
            요청 헤더 `Accept`에 `application/json`도 넣어야 권한 오류를 JSON으로 받을 수 있다.
        """,
    )
    @ApiResponses(
        SwaggerResponse(responseCode = "200", description = "스트림 시작"),
        SwaggerResponse(responseCode = "403", description = "모임 구성원이 아님 (NOT_GROUP_MEMBER)"),
        SwaggerResponse(responseCode = "404", description = "모임 없음 (GROUP_NOT_FOUND), 행사 없음 (EVENT_NOT_FOUND)"),
    )
    fun streamBudget(
        @Parameter(description = "모임 ID", example = "1") groupId: Long,
        @Parameter(description = "행사 ID", example = "1") eventId: Long,
        @Parameter(hidden = true) currentUserId: Long,
    ): SseEmitter
}
