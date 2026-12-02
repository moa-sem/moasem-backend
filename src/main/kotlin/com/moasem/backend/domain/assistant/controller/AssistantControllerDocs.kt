package com.moasem.backend.domain.assistant.controller

import com.moasem.backend.domain.assistant.dto.AssistantChatRequest
import com.moasem.backend.domain.assistant.dto.AssistantChatResponse
import com.moasem.backend.global.response.ApiResponse
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.responses.ApiResponses
import io.swagger.v3.oas.annotations.tags.Tag
import io.swagger.v3.oas.annotations.responses.ApiResponse as SwaggerResponse

@Tag(name = "Assistant", description = "AI 회계 비서")
interface AssistantControllerDocs {

    @Operation(
        summary = "AI 비서에게 질문",
        description = """
            모임의 행사·지출에 대해 자연어로 묻는다. 예: "이번 MT에서 식비 얼마 썼어?", "작년 MT보다 얼마나 더 썼어?"

            서버는 대화를 저장하지 않는다. 이전 대화를 `messages`에 함께 보내고, 마지막 항목은 이번 사용자 발화여야 한다.

            음성은 `audio`에 Base64로 싣는다(1MB 이하). "어제 다이소에서 비품 2만 3천 원"처럼 지출을 말하면
            `SPENDING_DRAFT` 카드가 온다. 초안일 뿐 저장되지 않으며, 증빙을 붙여 지출 신청 API로 신청해야 한다.
            지출 초안은 `eventId`를 보낸(행사 화면에서 연) 경우에만 만들어진다.

            카드 수치는 모델이 쓴 것이 아니라 서버가 조회한 값이다. 응답에 수 초가 걸린다.
        """,
    )
    @ApiResponses(
        SwaggerResponse(responseCode = "200", description = "답변 성공"),
        SwaggerResponse(
            responseCode = "400",
            description = "잘못된 대화 형식 (INVALID_INPUT_VALUE), 음성 형식 (UNSUPPORTED_FILE_TYPE), 음성 용량 (FILE_SIZE_EXCEEDED)",
        ),
        SwaggerResponse(responseCode = "403", description = "모임 구성원이 아님 (NOT_GROUP_MEMBER)"),
        SwaggerResponse(responseCode = "404", description = "모임 없음 (GROUP_NOT_FOUND), 이 모임의 행사가 아님 (EVENT_NOT_FOUND)"),
        SwaggerResponse(responseCode = "503", description = "AI 호출 실패 (ASSISTANT_UNAVAILABLE)"),
    )
    fun chat(
        @Parameter(description = "모임 ID", example = "1") groupId: Long,
        @Parameter(hidden = true) currentUserId: Long,
        request: AssistantChatRequest,
    ): ApiResponse<AssistantChatResponse>
}
