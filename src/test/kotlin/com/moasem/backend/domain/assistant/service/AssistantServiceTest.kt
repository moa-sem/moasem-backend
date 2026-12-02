package com.moasem.backend.domain.assistant.service

import com.moasem.backend.domain.assistant.dto.AssistantAudioRequest
import com.moasem.backend.domain.assistant.dto.AssistantCardType
import com.moasem.backend.domain.assistant.dto.AssistantChatRequest
import com.moasem.backend.domain.assistant.dto.AssistantMessage
import com.moasem.backend.domain.assistant.dto.AssistantRole
import com.moasem.backend.domain.assistant.service.port.AssistantAiClient
import com.moasem.backend.domain.assistant.service.port.AssistantAiException
import com.moasem.backend.domain.event.dto.EventDetailResponse
import com.moasem.backend.domain.event.dto.EventListResponse
import com.moasem.backend.domain.event.entity.EventStatus
import com.moasem.backend.domain.event.service.EventService
import com.moasem.backend.domain.spending.dto.SpendingListResponse
import com.moasem.backend.domain.spending.entity.SpendingStatus
import com.moasem.backend.domain.spending.entity.SpendingTag
import com.moasem.backend.domain.spending.service.SpendingService
import com.moasem.backend.global.error.BusinessException
import com.moasem.backend.global.error.ErrorCode
import com.moasem.backend.global.error.hasErrorCode
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.data.domain.PageImpl
import java.time.LocalDate
import java.time.LocalDateTime

class AssistantServiceTest {

    private val eventService = mockk<EventService>()
    private val spendingService = mockk<SpendingService>()

    /** 테스트마다 모델이 할 일을 바꿔 끼운다. 기본은 도구 없이 답한다. */
    private var model: (execute: (String, Map<String, Any?>) -> Map<String, Any?>) -> String = { "답변" }
    private val toolResults = mutableListOf<Map<String, Any?>>()
    private val aiClient = AssistantAiClient { _, _, _, _, execute ->
        model { name, args -> execute(name, args).also { toolResults += it } }
    }

    private val service = AssistantService(aiClient, eventService, spendingService)

    @BeforeEach
    fun setUp() {
        every { eventService.getEvents(GROUP_ID, USER_ID) } returns listOf(eventListItem(EVENT_ID, EventStatus.ACTIVE))
        every { eventService.getEvent(GROUP_ID, EVENT_ID, USER_ID) } returns eventDetail()
        every { spendingService.getSpendings(EVENT_ID, USER_ID, null, any()) } returns PageImpl(
            listOf(
                spending(1, 30_000, SpendingTag.MEAL, SpendingStatus.APPROVED),
                spending(2, 20_000, SpendingTag.MEAL, SpendingStatus.APPROVED),
                spending(3, 70_000, SpendingTag.VENUE, SpendingStatus.APPROVED),
                spending(4, 99_000, SpendingTag.MEAL, SpendingStatus.PENDING),
            ),
        )
    }

    @Test
    fun `요약 도구를 부르면 승인 지출만 태그별로 묶은 카드가 붙는다`() {
        model = { execute -> execute("get_event_summary", mapOf("eventId" to EVENT_ID.toInt())); "식비는 5만 원입니다." }

        val response = service.chat(GROUP_ID, USER_ID, ask("식비 얼마야?"))

        assertThat(response.answer).isEqualTo("식비는 5만 원입니다.")
        val card = response.cards.single().eventSummary!!
        assertThat(card.tagTotals.map { it.tag to it.amount })
            .containsExactly(SpendingTag.VENUE to 70_000L, SpendingTag.MEAL to 50_000L)
        assertThat(card.pendingCount).isEqualTo(1)
    }

    @Test
    fun `모델이 다른 모임의 행사를 지어내면 조회하지 않고 오류를 돌려준다`() {
        model = { execute -> execute("get_event_summary", mapOf("eventId" to 999)); "없는 행사입니다." }

        val response = service.chat(GROUP_ID, USER_ID, ask("999번 행사 알려줘"))

        assertThat(toolResults.single()).containsKey("error")
        assertThat(response.cards).isEmpty()
        verify(exactly = 0) { eventService.getEvent(any(), 999, any()) }
    }

    @Test
    fun `행사 화면에서 말한 지출은 초안 카드로 돌아온다`() {
        model = { execute ->
            execute(
                "draft_spending",
                mapOf("amount" to 23000, "spentOn" to "2026-12-01", "reason" to "다이소 비품", "tag" to "SUPPLIES"),
            )
            "초안을 만들었어요."
        }

        val response = service.chat(GROUP_ID, USER_ID, ask("어제 다이소에서 비품 2만 3천 원", eventId = EVENT_ID))

        val draft = response.cards.single { it.type == AssistantCardType.SPENDING_DRAFT }.spendingDraft!!
        assertThat(draft.amount).isEqualTo(23_000L)
        assertThat(draft.spentOn).isEqualTo(LocalDate.of(2026, 12, 1))
        assertThat(draft.tag).isEqualTo(SpendingTag.SUPPLIES)
        assertThat(draft.eventId).isEqualTo(EVENT_ID)
    }

    @Test
    fun `행사 밖에서는 지출 초안을 만들지 않는다`() {
        model = { execute -> execute("draft_spending", mapOf("amount" to 1000)); "행사 화면에서 말씀해 주세요." }

        val response = service.chat(GROUP_ID, USER_ID, ask("만 원 썼어"))

        assertThat(toolResults.single()).containsKey("error")
        assertThat(response.cards).isEmpty()
    }

    @Test
    fun `이 모임의 행사가 아닌 eventId로 열면 거부한다`() {
        assertThatThrownBy { service.chat(GROUP_ID, USER_ID, ask("안녕", eventId = 999)) }
            .isInstanceOf(BusinessException::class.java)
            .hasErrorCode(ErrorCode.EVENT_NOT_FOUND)
    }

    @Test
    fun `허용하지 않는 음성 형식은 거부한다`() {
        val request = ask("").copy(audio = AssistantAudioRequest("video/mp4", "AAAA"))

        assertThatThrownBy { service.chat(GROUP_ID, USER_ID, request) }
            .hasErrorCode(ErrorCode.UNSUPPORTED_FILE_TYPE)
    }

    @Test
    fun `AI 호출이 실패하면 503 코드로 바꾼다`() {
        model = { throw AssistantAiException("timeout") }

        assertThatThrownBy { service.chat(GROUP_ID, USER_ID, ask("식비?")) }
            .hasErrorCode(ErrorCode.ASSISTANT_UNAVAILABLE)
    }

    private fun ask(text: String, eventId: Long? = null) = AssistantChatRequest(
        messages = listOf(AssistantMessage(AssistantRole.USER, text)),
        eventId = eventId,
    )

    private fun eventListItem(id: Long, status: EventStatus) = EventListResponse(
        eventId = id,
        title = "겨울 MT",
        startAt = LocalDateTime.of(2026, 12, 1, 10, 0),
        endAt = LocalDateTime.of(2026, 12, 2, 10, 0),
        status = status,
        initialBudget = 500_000,
        totalBudget = 500_000,
        remainingBudget = 380_000,
        participantCount = null,
    )

    private fun eventDetail() = EventDetailResponse(
        eventId = EVENT_ID,
        groupId = GROUP_ID,
        title = "겨울 MT",
        description = null,
        startAt = LocalDateTime.of(2026, 12, 1, 10, 0),
        endAt = LocalDateTime.of(2026, 12, 2, 10, 0),
        status = EventStatus.ACTIVE,
        initialBudget = 500_000,
        additionalBudget = 0,
        totalBudget = 500_000,
        approvedSpending = 120_000,
        remainingBudget = 380_000,
    )

    private fun spending(id: Long, amount: Long, tag: SpendingTag, status: SpendingStatus) = SpendingListResponse(
        spendingId = id,
        applicantUserId = USER_ID,
        applicantName = "김모아",
        amount = amount,
        spentOn = LocalDate.of(2026, 12, 1),
        reason = "사유",
        tag = tag,
        tagLabel = tag.label,
        status = status,
        createdAt = null,
    )

    companion object {
        private const val GROUP_ID = 1L
        private const val USER_ID = 10L
        private const val EVENT_ID = 100L
    }
}
