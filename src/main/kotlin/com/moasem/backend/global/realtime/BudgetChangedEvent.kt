package com.moasem.backend.global.realtime

/**
 * 행사 화면의 예산 수치가 바뀌었다.
 *
 * 지출(spending)과 행사(event) 양쪽에서 발행하고, 실시간 스트림이 커밋 뒤에 받아 구독자에게
 * 최신 예산을 밀어 준다. 두 도메인이 서로를 몰라도 되도록 global에 둔다.
 *
 * @param amount 화면에 "32,000원 승인" 처럼 보여 줄 금액. 없으면 null
 * @param actorUserId 화면에 이름을 보여 줄 사용자(신청자 등). 없으면 null
 */
data class BudgetChangedEvent(
    val eventId: Long,
    val type: BudgetChangeType,
    val amount: Long? = null,
    val actorUserId: Long? = null,
)

enum class BudgetChangeType {
    SPENDING_REQUESTED,
    SPENDING_UPDATED,
    SPENDING_APPROVED,
    SPENDING_REJECTED,
    BUDGET_ADDED,
    EVENT_CLOSED,
}
