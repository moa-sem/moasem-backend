package com.moasem.backend.domain.assistant.dto

import com.moasem.backend.domain.spending.entity.SpendingTag
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.time.LocalDate

@Schema(description = "AI 비서 대화 요청. 서버는 대화를 저장하지 않으므로 이전 대화를 함께 보낸다.")
data class AssistantChatRequest(
    @field:Valid
    @field:Size(min = 1, max = 20, message = "대화는 1개 이상 20개 이하로 보내야 합니다.")
    @field:Schema(description = "이전 대화와 이번 질문. 마지막 항목이 이번 사용자 발화다.")
    val messages: List<AssistantMessage> = emptyList(),

    @field:Schema(description = "지금 보고 있는 행사. \"이번 행사\"가 가리키는 대상이 되고, 음성 지출 등록은 이 행사에만 된다.", example = "1", nullable = true)
    val eventId: Long? = null,

    @field:Valid
    @field:Schema(description = "이번 발화의 음성. 있으면 마지막 메시지의 text는 비워도 된다.", nullable = true)
    val audio: AssistantAudioRequest? = null,
)

@Schema(description = "대화 한 마디")
data class AssistantMessage(
    @field:Schema(description = "발화자", example = "USER")
    val role: AssistantRole,

    @field:Size(max = 1000, message = "메시지는 1000자 이하여야 합니다.")
    @field:Schema(description = "내용", example = "이번 MT에서 식비 얼마 썼어?")
    val text: String = "",
)

enum class AssistantRole { USER, ASSISTANT }

@Schema(description = "음성 메시지")
data class AssistantAudioRequest(
    @field:NotBlank
    @field:Schema(description = "audio/m4a, audio/mp4, audio/aac, audio/mpeg, audio/wav, audio/webm 중 하나", example = "audio/m4a")
    val mimeType: String,

    @field:NotBlank
    @field:Schema(description = "Base64 인코딩한 음성. 1MB(약 1분) 이하.")
    val data: String,
)

@Schema(description = "AI 비서 답변")
data class AssistantChatResponse(
    @field:Schema(description = "답변 문장", example = "이번 MT 식비는 32만 4천 원입니다.")
    val answer: String,

    @field:Schema(description = "답변에 곁들일 카드. 수치는 모델이 아니라 DB에서 조회한 값이다.")
    val cards: List<AssistantCard>,
)

@Schema(description = "답변 카드. type에 해당하는 필드 하나만 채워진다.")
data class AssistantCard(
    val type: AssistantCardType,
    val eventSummary: EventSummaryCard? = null,
    val spendingDraft: SpendingDraftCard? = null,
)

enum class AssistantCardType { EVENT_SUMMARY, SPENDING_DRAFT }

@Schema(description = "행사 예산 요약. 승인된 지출만 집계한다.")
data class EventSummaryCard(
    val eventId: Long,
    val title: String,
    val totalBudget: Long,
    val approvedSpending: Long,
    @field:Schema(description = "예산 초과면 음수")
    val remainingBudget: Long,
    val pendingCount: Int,
    @field:Schema(description = "금액 내림차순")
    val tagTotals: List<TagTotal>,
) {
    data class TagTotal(val tag: SpendingTag, val label: String, val amount: Long, val count: Int)
}

@Schema(description = "음성·대화로 만든 지출 신청 초안. 저장되지 않았으며, 증빙을 붙여 신청해야 한다.")
data class SpendingDraftCard(
    val eventId: Long,
    val amount: Long?,
    val spentOn: LocalDate?,
    val reason: String?,
    val tag: SpendingTag?,
    val tagLabel: String?,
    val otherDetail: String?,
)
