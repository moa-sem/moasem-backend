package com.moasem.backend.domain.event.controller

import com.moasem.backend.domain.event.service.BudgetStreamService
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter

/** 행사 예산 실시간 스트림. 문서 정의는 [BudgetStreamControllerDocs]에 둔다. */
@RestController
@RequestMapping("/api/v1/groups/{groupId}/events")
class BudgetStreamController(
    private val budgetStreamService: BudgetStreamService,
) : BudgetStreamControllerDocs {

    /**
     * `produces`를 걸지 않는다. 걸면 권한 오류 같은 JSON 응답을 이 경로에서 내보낼 수 없어
     * 403 대신 406이 나간다. 성공 응답의 Content-Type은 SseEmitter가 정한다.
     */
    @GetMapping("/{eventId}/budget-stream")
    override fun streamBudget(
        @PathVariable groupId: Long,
        @PathVariable eventId: Long,
        @AuthenticationPrincipal currentUserId: Long,
    ): SseEmitter = budgetStreamService.subscribe(groupId, eventId, currentUserId)
}
