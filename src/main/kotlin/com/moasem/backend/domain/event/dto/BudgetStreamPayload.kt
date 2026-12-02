package com.moasem.backend.domain.event.dto

import com.moasem.backend.domain.event.entity.EventStatus
import com.moasem.backend.global.realtime.BudgetChangeType
import io.swagger.v3.oas.annotations.media.Schema

@Schema(description = "실시간 예산. 연결 직후 한 번, 이후 바뀔 때마다 `budget` 이벤트로 온다.")
data class BudgetStreamPayload(
    val eventId: Long,
    val status: EventStatus,
    val totalBudget: Long,
    val approvedSpending: Long,
    @field:Schema(description = "예산 초과면 음수")
    val remainingBudget: Long,
    @field:Schema(description = "승인 대기 중인 지출 신청 수")
    val pendingCount: Long,
    @field:Schema(description = "무엇이 바뀌었는지. 연결 직후 첫 메시지는 null", nullable = true)
    val change: Change?,
) {
    data class Change(
        val type: BudgetChangeType,
        val amount: Long?,
        @field:Schema(description = "신청자·처리자 이름. 없으면 null", nullable = true)
        val actorName: String?,
    )
}
