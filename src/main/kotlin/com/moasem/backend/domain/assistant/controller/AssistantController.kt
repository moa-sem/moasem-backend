package com.moasem.backend.domain.assistant.controller

import com.moasem.backend.domain.assistant.dto.AssistantChatRequest
import com.moasem.backend.domain.assistant.dto.AssistantChatResponse
import com.moasem.backend.domain.assistant.service.AssistantService
import com.moasem.backend.global.response.ApiResponse
import jakarta.validation.Valid
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/** AI 회계 비서. API 설명은 [AssistantControllerDocs]에 있다. */
@RestController
@RequestMapping("/api/v1/groups/{groupId}/assistant")
class AssistantController(
    private val assistantService: AssistantService,
) : AssistantControllerDocs {

    @PostMapping("/chat")
    override fun chat(
        @PathVariable groupId: Long,
        @AuthenticationPrincipal currentUserId: Long,
        @Valid @RequestBody request: AssistantChatRequest,
    ): ApiResponse<AssistantChatResponse> =
        ApiResponse.success(assistantService.chat(groupId, currentUserId, request))
}
