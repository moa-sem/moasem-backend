package com.moasem.backend.domain.assistant.service

import com.moasem.backend.domain.assistant.dto.AssistantCard
import com.moasem.backend.domain.assistant.dto.AssistantCardType
import com.moasem.backend.domain.assistant.dto.AssistantChatRequest
import com.moasem.backend.domain.assistant.dto.AssistantChatResponse
import com.moasem.backend.domain.assistant.dto.AssistantRole
import com.moasem.backend.domain.assistant.dto.EventSummaryCard
import com.moasem.backend.domain.assistant.dto.SpendingDraftCard
import com.moasem.backend.domain.assistant.service.port.AssistantAiClient
import com.moasem.backend.domain.assistant.service.port.AssistantAiException
import com.moasem.backend.domain.assistant.service.port.AssistantAudio
import com.moasem.backend.domain.assistant.service.port.AssistantTool
import com.moasem.backend.domain.assistant.service.port.AssistantTurn
import com.moasem.backend.domain.event.dto.EventListResponse
import com.moasem.backend.domain.event.entity.EventStatus
import com.moasem.backend.domain.event.service.EventService
import com.moasem.backend.domain.spending.dto.SpendingListResponse
import com.moasem.backend.domain.spending.entity.SpendingStatus
import com.moasem.backend.domain.spending.entity.SpendingTag
import com.moasem.backend.domain.spending.service.SpendingService
import com.moasem.backend.global.error.BusinessException
import com.moasem.backend.global.error.ErrorCode
import org.slf4j.LoggerFactory
import org.springframework.data.domain.PageRequest
import org.springframework.stereotype.Service
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/**
 * AI 회계 비서.
 *
 * 모델에게 DB나 SQL을 주지 않는다. 기존 [EventService]·[SpendingService]를 도구로 감싸 넘기므로
 * 모델이 볼 수 있는 범위는 사용자가 앱에서 볼 수 있는 범위와 같고, 권한 검증도 그대로 탄다.
 * 답변에 붙는 카드 수치는 모델 출력이 아니라 도구가 조회한 값으로 만든다.
 *
 * 트랜잭션을 걸지 않는다. AI 응답을 기다리는 동안 DB 커넥션을 붙잡지 않기 위해서다.
 * 도구가 부르는 서비스 메서드가 각자 짧은 읽기 트랜잭션을 연다.
 */
@Service
class AssistantService(
    private val aiClient: AssistantAiClient,
    private val eventService: EventService,
    private val spendingService: SpendingService,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    fun chat(groupId: Long, currentUserId: Long, request: AssistantChatRequest): AssistantChatResponse {
        validate(request)
        // 모임 구성원 검증을 겸한다. 구성원이 아니면 여기서 끝난다.
        val events = eventService.getEvents(groupId, currentUserId)
        val currentEvent = request.eventId?.let { id ->
            events.find { it.eventId == id } ?: throw BusinessException(ErrorCode.EVENT_NOT_FOUND)
        }

        val session = ToolSession(groupId, currentUserId, events, currentEvent)
        val answer = try {
            aiClient.chat(
                systemInstruction = systemInstruction(events, currentEvent),
                history = request.messages.map { AssistantTurn(it.role == AssistantRole.USER, it.text.trim()) },
                audio = request.audio?.let { AssistantAudio(it.mimeType, it.data) },
                tools = TOOLS,
                execute = session::execute,
            )
        } catch (e: AssistantAiException) {
            log.warn("AI 비서 응답 실패. groupId={}", groupId, e)
            throw BusinessException(ErrorCode.ASSISTANT_UNAVAILABLE)
        }
        return AssistantChatResponse(answer = answer, cards = session.cards())
    }

    private fun validate(request: AssistantChatRequest) {
        val last = request.messages.lastOrNull()
        if (last == null || last.role != AssistantRole.USER) {
            throw BusinessException(ErrorCode.INVALID_INPUT_VALUE, "마지막 메시지는 사용자 발화여야 합니다.")
        }
        val audio = request.audio
        if (last.text.isBlank() && audio == null) {
            throw BusinessException(ErrorCode.INVALID_INPUT_VALUE, "질문 내용이나 음성이 필요합니다.")
        }
        if (audio != null) {
            if (audio.mimeType !in AUDIO_MIME_TYPES) throw BusinessException(ErrorCode.UNSUPPORTED_FILE_TYPE)
            // Base64는 원본보다 4/3배 크다. 디코딩하지 않고 길이로만 잰다.
            if (audio.data.length > MAX_AUDIO_BYTES / 3 * 4) throw BusinessException(ErrorCode.FILE_SIZE_EXCEEDED)
        }
    }

    private fun systemInstruction(events: List<EventListResponse>, currentEvent: EventListResponse?): String {
        val eventLines = events.joinToString("\n") {
            "- id=${it.eventId} \"${it.title}\" ${it.startAt.toLocalDate()}~${it.endAt.toLocalDate()} " +
                "${if (it.status == EventStatus.ACTIVE) "진행중" else "마감"} 총예산 ${won(it.totalBudget)} 잔액 ${won(it.remainingBudget)}"
        }.ifEmpty { "(행사 없음)" }

        return """
            너는 동아리·모임 공금 앱 "모아셈"의 회계 비서다. 한국어 존댓말로 짧고 정확하게 답한다.

            오늘 날짜: ${LocalDate.now(SEOUL)}
            사용자가 지금 보고 있는 행사: ${currentEvent?.let { "id=${it.eventId} \"${it.title}\"" } ?: "없음"}
            이 모임의 행사 목록(최신순):
            $eventLines

            규칙
            - 금액·건수는 반드시 도구로 조회한 값만 말한다. 추측하거나 계산을 지어내지 않는다.
            - "이번 행사"는 사용자가 보고 있는 행사, 없으면 가장 최근 행사다. 이름이 비슷하면 날짜로 구분한다.
            - 비교 질문은 각 행사를 모두 조회한 뒤 답한다.
            - 사용자가 지출을 등록·신청하려고 하면(예: "어제 다이소에서 비품 2만 3천 원") draft_spending을 호출하고,
              영수증 사진을 붙여 신청을 마쳐야 한다고 안내한다. 지출을 직접 저장하지는 못한다.
            - 앱 데이터와 무관한 질문에는 회계 비서라서 답하기 어렵다고 짧게 말한다.

            답변 형식
            - 정보를 알려 주는 답변은 개조식으로 쓴다. 첫 줄은 한 문장 요약, 그 아래는 항목마다 줄을 바꿔 "• "로 시작한다.
            - 항목은 "이름: 값" 꼴로 짧게 쓴다. 문장으로 늘이지 않는다.
            - 비교 답변은 행사마다 한 줄씩 쓰고, 마지막 항목에 차이를 쓴다.
            - 지출 초안 안내나 거절처럼 정보가 아닌 답변은 한두 문장으로 쓴다.
            - 마크다운(표, 제목, **굵게**, "-"나 "*" 목록)을 쓰지 않는다. 목록 기호는 "• "만 쓴다.
              차트 카드는 답변 아래에 앱이 따로 붙인다.

            금액 표기 (반드시 지킨다)
            - 금액은 아라비아 숫자, 천 단위 쉼표, "원"으로만 쓴다. 예: 324,000원 / 5,000원 / 1,250,000원
            - "32만 4천 원", "삼십이만 원", "약 30만 원", "30만원대"처럼 만·천 단위, 한글 수사, 어림값은 절대 쓰지 않는다.
              도구가 준 값을 반올림하지 말고 그대로 쓴다.
            - 잔액이 음수면 "잔액: -12,000원"이 아니라 "초과: 12,000원"으로 쓴다.
            - 건수도 숫자로 쓴다. 예: 3건

            답변 예시
            겨울 MT 예산 현황입니다.
            • 총예산: 500,000원
            • 사용: 173,000원
            • 잔액: 327,000원
            • 승인 대기: 2건

            겨울 MT가 가을 MT보다 52,000원 더 썼습니다.
            • 겨울 MT: 324,000원
            • 가을 MT: 272,000원
            • 차이: 52,000원
        """.trimIndent()
    }

    /** 모델이 프롬프트의 표기를 그대로 따라 쓰므로, 여기서도 답변에 요구하는 금액 표기를 쓴다. */
    private fun won(amount: Long) = String.format(Locale.US, "%,d원", amount)

    /**
     * 한 번의 대화 요청 동안 도구 실행과 카드 수집을 맡는다.
     *
     * 도구 실패는 예외로 끊지 않고 모델에게 오류로 돌려준다. 모델이 "그 행사는 없다"고
     * 사용자에게 설명하거나 다른 행사를 다시 조회할 수 있어야 하기 때문이다.
     */
    private inner class ToolSession(
        private val groupId: Long,
        private val userId: Long,
        private val events: List<EventListResponse>,
        private val currentEvent: EventListResponse?,
    ) {
        private val summaries = linkedMapOf<Long, EventSummaryCard>()
        private var draft: SpendingDraftCard? = null

        fun cards(): List<AssistantCard> =
            summaries.values.map { AssistantCard(AssistantCardType.EVENT_SUMMARY, eventSummary = it) } +
                listOfNotNull(draft?.let { AssistantCard(AssistantCardType.SPENDING_DRAFT, spendingDraft = it) })

        fun execute(name: String, args: Map<String, Any?>): Map<String, Any?> = try {
            when (name) {
                TOOL_SUMMARY -> summary(requireEventId(args))
                TOOL_SPENDINGS -> spendingLines(requireEventId(args), args)
                TOOL_DRAFT -> draftSpending(args)
                else -> error("없는 도구입니다: $name")
            }
        } catch (e: BusinessException) {
            mapOf("error" to e.message)
        } catch (e: IllegalArgumentException) {
            mapOf("error" to e.message)
        } catch (e: IllegalStateException) {
            mapOf("error" to e.message)
        }

        /** 모델이 다른 모임의 행사 ID를 지어내도 이 모임 목록에 없으면 거른다. */
        private fun requireEventId(args: Map<String, Any?>): Long {
            val id = (args["eventId"] as? Number)?.toLong() ?: throw IllegalArgumentException("eventId가 필요합니다.")
            require(events.any { it.eventId == id }) { "이 모임에 없는 행사입니다. eventId=$id" }
            return id
        }

        private fun summary(eventId: Long): Map<String, Any?> {
            val event = eventService.getEvent(groupId, eventId, userId)
            val spendings = allSpendings(eventId)
            val approved = spendings.filter { it.status == SpendingStatus.APPROVED }
            val tagTotals = approved.groupBy { it.tag }
                .map { (tag, list) -> EventSummaryCard.TagTotal(tag, tag.label, list.sumOf { it.amount }, list.size) }
                .sortedByDescending { it.amount }

            val card = EventSummaryCard(
                eventId = eventId,
                title = event.title,
                totalBudget = event.totalBudget,
                approvedSpending = event.approvedSpending,
                remainingBudget = event.remainingBudget,
                pendingCount = spendings.count { it.status == SpendingStatus.PENDING },
                tagTotals = tagTotals,
            )
            summaries[eventId] = card

            return mapOf(
                "title" to card.title,
                "status" to event.status.name,
                "startAt" to event.startAt.toLocalDate().toString(),
                "endAt" to event.endAt.toLocalDate().toString(),
                "initialBudget" to event.initialBudget,
                "additionalBudget" to event.additionalBudget,
                "totalBudget" to card.totalBudget,
                "approvedSpending" to card.approvedSpending,
                "remainingBudget" to card.remainingBudget,
                "pendingCount" to card.pendingCount,
                "pendingAmount" to spendings.filter { it.status == SpendingStatus.PENDING }.sumOf { it.amount },
                "rejectedCount" to spendings.count { it.status == SpendingStatus.REJECTED },
                "approvedByTag" to tagTotals.map { mapOf("tag" to it.label, "amount" to it.amount, "count" to it.count) },
            )
        }

        private fun spendingLines(eventId: Long, args: Map<String, Any?>): Map<String, Any?> {
            val tag = (args["tag"] as? String)?.let { name -> SpendingTag.entries.find { it.name == name } }
            val status = (args["status"] as? String)?.let { name -> SpendingStatus.entries.find { it.name == name } }
            val matched = allSpendings(eventId)
                .filter { tag == null || it.tag == tag }
                .filter { status == null || it.status == status }
                .sortedByDescending { it.amount }

            return mapOf(
                "totalCount" to matched.size,
                "totalAmount" to matched.sumOf { it.amount },
                "items" to matched.take(MAX_SPENDING_LINES).map {
                    mapOf(
                        "spentOn" to it.spentOn.toString(),
                        "amount" to it.amount,
                        "reason" to it.reason,
                        "tag" to it.tagLabel,
                        "applicant" to it.applicantName,
                        "status" to it.status.name,
                    )
                },
            )
        }

        private fun draftSpending(args: Map<String, Any?>): Map<String, Any?> {
            val event = currentEvent ?: throw IllegalStateException(
                "행사 화면에서만 지출을 등록할 수 있습니다. 사용자에게 행사 화면으로 이동해 다시 말해 달라고 안내하라.",
            )
            check(event.status == EventStatus.ACTIVE) { "마감된 행사에는 지출을 등록할 수 없습니다." }

            val tag = (args["tag"] as? String)?.let { name -> SpendingTag.entries.find { it.name == name } }
            draft = SpendingDraftCard(
                eventId = event.eventId,
                amount = (args["amount"] as? Number)?.toLong()?.takeIf { it > 0 },
                spentOn = (args["spentOn"] as? String)?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
                reason = (args["reason"] as? String)?.trim()?.takeIf { it.isNotBlank() },
                tag = tag,
                tagLabel = tag?.label,
                otherDetail = (args["otherDetail"] as? String)?.trim()?.takeIf { it.isNotBlank() },
            )
            return mapOf("result" to "신청서 초안을 사용자 화면에 띄웠다. 아직 저장되지 않았다.")
        }

        private fun allSpendings(eventId: Long): List<SpendingListResponse> =
            spendingService.getSpendings(eventId, userId, null, PageRequest.of(0, MAX_SPENDINGS)).content
    }

    companion object {
        private val SEOUL = ZoneId.of("Asia/Seoul")

        private const val MAX_AUDIO_BYTES = 1024 * 1024
        private val AUDIO_MIME_TYPES = setOf("audio/m4a", "audio/mp4", "audio/aac", "audio/mpeg", "audio/wav", "audio/webm")

        /** ponytail: 행사당 지출을 한 번에 다 읽는다. 행사 하나에 수천 건이 쌓이면 집계 쿼리로 바꾼다. */
        private const val MAX_SPENDINGS = 1000

        /** 모델 입력이 길어지면 느려진다. 큰 금액 순으로 이만큼만 보여 준다. */
        private const val MAX_SPENDING_LINES = 30

        private const val TOOL_SUMMARY = "get_event_summary"
        private const val TOOL_SPENDINGS = "list_spendings"
        private const val TOOL_DRAFT = "draft_spending"

        private val TAG_GUIDE = SpendingTag.entries.joinToString(", ") { "${it.name}(${it.label})" }

        val TOOLS = listOf(
            AssistantTool(
                name = TOOL_SUMMARY,
                description = "행사 하나의 예산·승인 지출·잔액·태그별 지출 합계를 조회한다. 금액 질문과 비교 질문에 쓴다.",
                parameters = mapOf(
                    "type" to "OBJECT",
                    "properties" to mapOf("eventId" to mapOf("type" to "INTEGER", "description" to "행사 id")),
                    "required" to listOf("eventId"),
                ),
            ),
            AssistantTool(
                name = TOOL_SPENDINGS,
                description = "행사의 지출 건별 내역(날짜·금액·사유·태그·신청자·상태)을 금액이 큰 순으로 조회한다. " +
                    "누가·무엇에 썼는지, 가장 큰 지출, 대기 중인 신청 같은 질문에 쓴다.",
                parameters = mapOf(
                    "type" to "OBJECT",
                    "properties" to mapOf(
                        "eventId" to mapOf("type" to "INTEGER", "description" to "행사 id"),
                        "tag" to mapOf("type" to "STRING", "enum" to SpendingTag.entries.map { it.name }, "description" to TAG_GUIDE),
                        "status" to mapOf(
                            "type" to "STRING",
                            "enum" to SpendingStatus.entries.map { it.name },
                            "description" to "PENDING(대기), APPROVED(승인), REJECTED(반려)",
                        ),
                    ),
                    "required" to listOf("eventId"),
                ),
            ),
            AssistantTool(
                name = TOOL_DRAFT,
                description = "사용자가 말한 지출로 신청서 초안을 만들어 화면에 띄운다. 저장은 사용자가 영수증을 붙여 직접 한다. " +
                    "말하지 않은 값은 비워 둔다. '어제', '지난 토요일'은 오늘 날짜 기준으로 바꾼다.",
                parameters = mapOf(
                    "type" to "OBJECT",
                    "properties" to mapOf(
                        "amount" to mapOf("type" to "INTEGER", "description" to "금액(원)"),
                        "spentOn" to mapOf("type" to "STRING", "description" to "지출일 YYYY-MM-DD"),
                        "reason" to mapOf("type" to "STRING", "description" to "지출 사유. 상호명과 내용을 짧게. 예: 다이소 비품 구매"),
                        "tag" to mapOf("type" to "STRING", "enum" to SpendingTag.entries.map { it.name }, "description" to TAG_GUIDE),
                        "otherDetail" to mapOf("type" to "STRING", "description" to "tag가 OTHER일 때만 상세 분류"),
                    ),
                ),
            ),
        )
    }
}
