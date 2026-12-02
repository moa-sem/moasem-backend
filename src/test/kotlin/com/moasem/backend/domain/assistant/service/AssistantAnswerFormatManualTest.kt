package com.moasem.backend.domain.assistant.service

import com.moasem.backend.domain.assistant.dto.AssistantChatRequest
import com.moasem.backend.domain.assistant.dto.AssistantMessage
import com.moasem.backend.domain.assistant.dto.AssistantRole
import com.moasem.backend.domain.assistant.service.adapter.GeminiAssistantAiClient
import com.moasem.backend.domain.event.dto.EventDetailResponse
import com.moasem.backend.domain.event.dto.EventListResponse
import com.moasem.backend.domain.event.entity.EventStatus
import com.moasem.backend.domain.event.service.EventService
import com.moasem.backend.domain.report.service.adapter.ai.GeminiProperties
import com.moasem.backend.domain.spending.dto.SpendingListResponse
import com.moasem.backend.domain.spending.entity.SpendingStatus
import com.moasem.backend.domain.spending.entity.SpendingTag
import com.moasem.backend.domain.spending.service.SpendingService
import io.mockk.every
import io.mockk.mockk
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.springframework.data.domain.PageImpl
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * 실제 서비스 프롬프트로 Gemini에 물어 답변 형식을 확인한다.
 *
 * 프롬프트를 고칠 때 개조식·숫자 금액 규칙이 실제로 지켜지는지 본다. 모델 출력이라 일반 빌드에는 넣지 않는다.
 *
 *     GEMINI_MANUAL_TEST=true ./gradlew test --tests "*AssistantAnswerFormatManualTest*"
 */
@EnabledIfEnvironmentVariable(named = "GEMINI_MANUAL_TEST", matches = "true")
@EnabledIfEnvironmentVariable(named = "GEMINI_API_KEY", matches = ".+")
class AssistantAnswerFormatManualTest {

    private val eventService = mockk<EventService>()
    private val spendingService = mockk<SpendingService>()
    private val service = AssistantService(
        GeminiAssistantAiClient(GeminiProperties(apiKey = System.getenv("GEMINI_API_KEY"))),
        eventService,
        spendingService,
    )

    init {
        every { eventService.getEvents(GROUP_ID, USER_ID) } returns listOf(
            listItem(WINTER, "겨울 MT", 500_000, 173_000, EventStatus.ACTIVE),
            listItem(AUTUMN, "가을 MT", 400_000, 121_000, EventStatus.CLOSED),
        )
        every { eventService.getEvent(GROUP_ID, WINTER, USER_ID) } returns detail(WINTER, "겨울 MT", 500_000, 173_000)
        every { eventService.getEvent(GROUP_ID, AUTUMN, USER_ID) } returns detail(AUTUMN, "가을 MT", 400_000, 121_000)
        every { spendingService.getSpendings(WINTER, USER_ID, null, any()) } returns PageImpl(
            listOf(
                spending(1, 98_000, SpendingTag.MEAL, SpendingStatus.APPROVED, "김모아"),
                spending(2, 52_000, SpendingTag.VENUE, SpendingStatus.APPROVED, "이세미"),
                spending(3, 23_000, SpendingTag.SUPPLIES, SpendingStatus.APPROVED, "김모아"),
                spending(4, 41_000, SpendingTag.MEAL, SpendingStatus.PENDING, "박정산"),
            ),
        )
        every { spendingService.getSpendings(AUTUMN, USER_ID, null, any()) } returns PageImpl(
            listOf(
                spending(5, 76_000, SpendingTag.MEAL, SpendingStatus.APPROVED, "김모아"),
                spending(6, 45_000, SpendingTag.TRANSPORTATION, SpendingStatus.APPROVED, "이세미"),
            ),
        )
    }

    @ParameterizedTest
    @ValueSource(strings = ["이번 행사 예산 얼마 남았어?", "겨울 MT랑 가을 MT 지출 비교해줘", "식비 얼마 썼어?", "누가 제일 많이 썼어?"])
    fun `정보 답변은 개조식이고 금액은 숫자로만 쓴다`(question: String) {
        val answer = service.chat(
            GROUP_ID,
            USER_ID,
            AssistantChatRequest(messages = listOf(AssistantMessage(AssistantRole.USER, question)), eventId = WINTER),
        ).answer

        println("\n===== Q: $question =====\n$answer\n")

        assertThat(answer).contains("• ")
        assertThat(answer).containsPattern("\\d{1,3}(,\\d{3})+원")
        // 만·천 단위 표기, 한글 수사, 어림값이 섞이면 안 된다.
        assertThat(answer).doesNotContainPattern("\\d\\s*만|\\d\\s*천\\s*원|[일이삼사오육칠팔구십백]+만\\s*원|약\\s*\\d")
        assertThat(answer).doesNotContain("**", "- ")
    }

    private fun listItem(id: Long, title: String, budget: Long, spent: Long, status: EventStatus) = EventListResponse(
        eventId = id, title = title,
        startAt = LocalDateTime.of(2026, 11, 1, 10, 0), endAt = LocalDateTime.of(2026, 11, 2, 10, 0),
        status = status, initialBudget = budget, totalBudget = budget, remainingBudget = budget - spent, participantCount = null,
    )

    private fun detail(id: Long, title: String, budget: Long, spent: Long) = EventDetailResponse(
        eventId = id, groupId = GROUP_ID, title = title, description = null,
        startAt = LocalDateTime.of(2026, 11, 1, 10, 0), endAt = LocalDateTime.of(2026, 11, 2, 10, 0),
        status = EventStatus.ACTIVE, initialBudget = budget, additionalBudget = 0, totalBudget = budget,
        approvedSpending = spent, remainingBudget = budget - spent,
    )

    private fun spending(id: Long, amount: Long, tag: SpendingTag, status: SpendingStatus, name: String) = SpendingListResponse(
        spendingId = id, applicantUserId = id, applicantName = name, amount = amount,
        spentOn = LocalDate.of(2026, 11, 1), reason = "${tag.label} 지출", tag = tag, tagLabel = tag.label,
        status = status, createdAt = null,
    )

    companion object {
        private const val GROUP_ID = 1L
        private const val USER_ID = 10L
        private const val WINTER = 100L
        private const val AUTUMN = 90L
    }
}
