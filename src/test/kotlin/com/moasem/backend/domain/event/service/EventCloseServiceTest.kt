package com.moasem.backend.domain.event.service

import com.moasem.backend.domain.event.entity.Event
import com.moasem.backend.domain.event.entity.EventStatus
import com.moasem.backend.domain.event.repository.BudgetAdditionRepository
import com.moasem.backend.domain.event.repository.EventRepository
import com.moasem.backend.domain.event.service.port.ApprovedSpendingTotalProvider
import com.moasem.backend.domain.event.service.port.EventSettlementSnapshot
import com.moasem.backend.domain.event.service.port.EventSettlementSnapshotRecorder
import com.moasem.backend.domain.event.service.port.GroupAccessProvider
import com.moasem.backend.domain.event.service.port.PendingSpendingCountProvider
import com.moasem.backend.domain.event.service.port.ReportGenerationRequester
import com.moasem.backend.global.error.ErrorCode
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatCode
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.time.LocalDateTime

class EventCloseServiceTest {

    private val eventRepository = mockk<EventRepository>()
    private val groupAccessProvider = mockk<GroupAccessProvider>()
    private val pendingSpendingCountProvider = mockk<PendingSpendingCountProvider>()
    private val reportGenerationRequester = mockk<ReportGenerationRequester>()
    private val budgetAdditionRepository = mockk<BudgetAdditionRepository>()
    private val approvedSpendingTotalProvider = mockk<ApprovedSpendingTotalProvider>()
    private val eventSettlementSnapshotRecorder = mockk<EventSettlementSnapshotRecorder>()
    private lateinit var eventCloseService: EventCloseService

    @BeforeEach
    fun setUp() {
        eventCloseService = EventCloseService(
            eventRepository,
            groupAccessProvider,
            pendingSpendingCountProvider,
            reportGenerationRequester,
            budgetAdditionRepository,
            approvedSpendingTotalProvider,
            EventCloseDistributionCalculator(),
            eventSettlementSnapshotRecorder,
            mockk(relaxed = true),
        )
        TransactionSynchronizationManager.initSynchronization()
        every { groupAccessProvider.existsGroup(GROUP_ID) } returns true
        every { groupAccessProvider.isMember(GROUP_ID, OWNER_ID) } returns true
        every { groupAccessProvider.isOwner(GROUP_ID, OWNER_ID) } returns true
        every {
            eventRepository.findByIdAndGroupIdAndDeletedAtIsNullForUpdate(EVENT_ID, GROUP_ID)
        } returns event(EVENT_ID)
        every { pendingSpendingCountProvider.getPendingSpendingCount(EVENT_ID) } returns 0L
        every { reportGenerationRequester.requestReportGeneration(EVENT_ID) } returns Unit
        every { budgetAdditionRepository.sumAmountByEventId(EVENT_ID) } returns 0L
        every { approvedSpendingTotalProvider.getApprovedSpendingTotal(EVENT_ID) } returns 0L
        every { eventSettlementSnapshotRecorder.record(EVENT_ID, any()) } returns Unit
    }

    @AfterEach
    fun tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization()
        }
    }

    @Nested
    @DisplayName("행사 마감 확정")
    inner class CloseEvent {

        @Test
        fun `OWNER는 ACTIVE 행사를 마감한다`() {
            val response = closeEvent()

            assertThat(response.eventId).isEqualTo(EVENT_ID)
            assertThat(response.status).isEqualTo(EventStatus.CLOSED)
            assertThat(response.participantCount).isEqualTo(PARTICIPANT_COUNT)
            assertThat(response.closedAt).isNotNull()
            assertThat(response.refundPerPerson).isEqualTo(166_666L)
            assertThat(response.refundRemainder).isEqualTo(2L)
            assertThat(response.additionalChargePerPerson).isZero()
            assertThat(response.overCollectedAmount).isZero()
            verifyOrder {
                groupAccessProvider.existsGroup(GROUP_ID)
                groupAccessProvider.isMember(GROUP_ID, OWNER_ID)
                groupAccessProvider.isOwner(GROUP_ID, OWNER_ID)
                eventRepository.findByIdAndGroupIdAndDeletedAtIsNullForUpdate(EVENT_ID, GROUP_ID)
                pendingSpendingCountProvider.getPendingSpendingCount(EVENT_ID)
                budgetAdditionRepository.sumAmountByEventId(EVENT_ID)
                approvedSpendingTotalProvider.getApprovedSpendingTotal(EVENT_ID)
            }
        }

        @Test
        fun `마감 성공 시 상태 참여 인원 마감 시각을 Event에 기록한다`() {
            val event = event(EVENT_ID)
            every {
                eventRepository.findByIdAndGroupIdAndDeletedAtIsNullForUpdate(EVENT_ID, GROUP_ID)
            } returns event

            closeEvent()

            assertThat(event.status).isEqualTo(EventStatus.CLOSED)
            assertThat(event.participantCount).isEqualTo(PARTICIPANT_COUNT)
            assertThat(event.closedAt).isNotNull()
            verify(exactly = 0) { eventRepository.save(any<Event>()) }
        }

        @Test
        fun `마감 트랜잭션에서 최신 결산값을 스냅샷으로 저장한다`() {
            every { budgetAdditionRepository.sumAmountByEventId(EVENT_ID) } returns 100_000L
            every { approvedSpendingTotalProvider.getApprovedSpendingTotal(EVENT_ID) } returns 250_001L
            val snapshot = slot<EventSettlementSnapshot>()
            every { eventSettlementSnapshotRecorder.record(EVENT_ID, capture(snapshot)) } returns Unit

            closeEvent()

            assertThat(snapshot.captured.totalBudget).isEqualTo(600_000L)
            assertThat(snapshot.captured.approvedSpending).isEqualTo(250_001L)
            assertThat(snapshot.captured.remainingBudget).isEqualTo(349_999L)
            assertThat(snapshot.captured.participantCount).isEqualTo(PARTICIPANT_COUNT)
            assertThat(snapshot.captured.refundPerPerson).isEqualTo(116_666L)
            assertThat(snapshot.captured.refundRemainder).isEqualTo(1L)
            assertThat(snapshot.captured.closedAt).isNotNull()
        }

        @Test
        fun `양수 0 음수 잔액의 스냅샷은 분배 계산 결과와 일치한다`() {
            val captured = mutableListOf<EventSettlementSnapshot>()
            every { eventSettlementSnapshotRecorder.record(EVENT_ID, capture(captured)) } returns Unit

            listOf(499_999L, 500_000L, 500_002L).forEachIndexed { index, spent ->
                val current = event(EVENT_ID)
                every {
                    eventRepository.findByIdAndGroupIdAndDeletedAtIsNullForUpdate(EVENT_ID, GROUP_ID)
                } returns current
                every { approvedSpendingTotalProvider.getApprovedSpendingTotal(EVENT_ID) } returns spent
                closeEvent()
                if (index < 2) TransactionSynchronizationManager.clearSynchronization().also {
                    TransactionSynchronizationManager.initSynchronization()
                }
            }

            assertThat(captured.map { it.remainingBudget }).containsExactly(1L, 0L, -2L)
            assertThat(captured[0].refundPerPerson).isZero()
            assertThat(captured[0].refundRemainder).isEqualTo(1L)
            assertThat(captured[1].additionalChargePerPerson).isZero()
            assertThat(captured[2].additionalChargePerPerson).isEqualTo(1L)
            assertThat(captured[2].overCollectedAmount).isEqualTo(1L)
        }

        @Test
        fun `MEMBER는 행사를 마감할 수 없다`() {
            every { groupAccessProvider.isOwner(GROUP_ID, OWNER_ID) } returns false

            assertThatThrownBy { closeEvent() }
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.NOT_GROUP_OWNER)

            verify(exactly = 0) { eventRepository.findByIdAndGroupIdAndDeletedAtIsNullForUpdate(any(), any()) }
            verifyClosePortsNotCalled()
        }

        @Test
        fun `비소속 사용자는 행사를 마감할 수 없다`() {
            every { groupAccessProvider.isMember(GROUP_ID, OWNER_ID) } returns false

            assertThatThrownBy { closeEvent() }
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.NOT_GROUP_MEMBER)

            verify(exactly = 0) { groupAccessProvider.isOwner(any(), any()) }
            verify(exactly = 0) { eventRepository.findByIdAndGroupIdAndDeletedAtIsNullForUpdate(any(), any()) }
            verifyClosePortsNotCalled()
        }

        @Test
        fun `존재하지 않는 모임의 행사는 마감할 수 없다`() {
            every { groupAccessProvider.existsGroup(GROUP_ID) } returns false

            assertThatThrownBy { closeEvent() }
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.GROUP_NOT_FOUND)

            verify(exactly = 0) { groupAccessProvider.isMember(any(), any()) }
            verify(exactly = 0) { groupAccessProvider.isOwner(any(), any()) }
            verify(exactly = 0) { eventRepository.findByIdAndGroupIdAndDeletedAtIsNullForUpdate(any(), any()) }
            verifyClosePortsNotCalled()
        }

        @Test
        fun `존재하지 않는 행사는 마감할 수 없다`() {
            every {
                eventRepository.findByIdAndGroupIdAndDeletedAtIsNullForUpdate(EVENT_ID, GROUP_ID)
            } returns null

            assertThatThrownBy { closeEvent() }
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.EVENT_NOT_FOUND)

            verifyClosePortsNotCalled()
        }

        @Test
        fun `다른 모임에 속한 행사는 마감할 수 없다`() {
            every {
                eventRepository.findByIdAndGroupIdAndDeletedAtIsNullForUpdate(EVENT_ID, GROUP_ID)
            } returns null

            assertThatThrownBy { closeEvent() }
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.EVENT_NOT_FOUND)

            verifyClosePortsNotCalled()
        }

        @Test
        fun `논리 삭제된 행사는 마감 대상에서 제외한다`() {
            every {
                eventRepository.findByIdAndGroupIdAndDeletedAtIsNullForUpdate(EVENT_ID, GROUP_ID)
            } returns null

            assertThatThrownBy { closeEvent() }
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.EVENT_NOT_FOUND)

            verify { eventRepository.findByIdAndGroupIdAndDeletedAtIsNullForUpdate(EVENT_ID, GROUP_ID) }
            verifyClosePortsNotCalled()
        }

        @Test
        fun `이미 CLOSED인 행사는 중복 마감할 수 없다`() {
            every {
                eventRepository.findByIdAndGroupIdAndDeletedAtIsNullForUpdate(EVENT_ID, GROUP_ID)
            } returns closedEvent(EVENT_ID)

            assertThatThrownBy { closeEvent() }
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.EVENT_ALREADY_CLOSED)

            verifyClosePortsNotCalled()
        }

        @Test
        fun `참여 인원이 0명 또는 음수이면 행사를 마감할 수 없다`() {
            val event = event(EVENT_ID)
            every {
                eventRepository.findByIdAndGroupIdAndDeletedAtIsNullForUpdate(EVENT_ID, GROUP_ID)
            } returns event

            listOf(0, -1).forEach { invalidParticipantCount ->
                assertThatThrownBy { closeEvent(participantCount = invalidParticipantCount) }
                    .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_INPUT_VALUE)
            }

            assertThat(event.status).isEqualTo(EventStatus.ACTIVE)
            assertThat(event.participantCount).isNull()
            assertThat(event.closedAt).isNull()
            verifyClosePortsNotCalled()
        }

        @Test
        fun `PENDING 지출 신청이 있으면 행사를 마감할 수 없다`() {
            val event = event(EVENT_ID)
            every {
                eventRepository.findByIdAndGroupIdAndDeletedAtIsNullForUpdate(EVENT_ID, GROUP_ID)
            } returns event
            every { pendingSpendingCountProvider.getPendingSpendingCount(EVENT_ID) } returns 1L

            assertThatThrownBy { closeEvent() }
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.EVENT_HAS_PENDING_SPENDING)

            assertThat(event.status).isEqualTo(EventStatus.ACTIVE)
            assertThat(event.participantCount).isNull()
            assertThat(event.closedAt).isNull()
            assertThat(TransactionSynchronizationManager.getSynchronizations()).isEmpty()
            verify(exactly = 0) { reportGenerationRequester.requestReportGeneration(any()) }
        }

        @Test
        fun `정상 마감 시에만 보고서 생성 요청을 커밋 이후 실행한다`() {
            closeEvent()

            verify(exactly = 0) { reportGenerationRequester.requestReportGeneration(any()) }
            val synchronization = TransactionSynchronizationManager.getSynchronizations().single()

            synchronization.afterCommit()

            verify(exactly = 1) { reportGenerationRequester.requestReportGeneration(EVENT_ID) }
        }

        @Test
        fun `보고서 생성 요청 실패는 완료된 행사 마감을 되돌리지 않는다`() {
            val event = event(EVENT_ID)
            every {
                eventRepository.findByIdAndGroupIdAndDeletedAtIsNullForUpdate(EVENT_ID, GROUP_ID)
            } returns event
            every {
                reportGenerationRequester.requestReportGeneration(EVENT_ID)
            } throws IllegalStateException("보고서 생성 실패")

            closeEvent()
            val synchronization = TransactionSynchronizationManager.getSynchronizations().single()

            assertThatCode { synchronization.afterCommit() }.doesNotThrowAnyException()
            assertThat(event.status).isEqualTo(EventStatus.CLOSED)
            assertThat(event.participantCount).isEqualTo(PARTICIPANT_COUNT)
            assertThat(event.closedAt).isNotNull()
        }
    }

    private fun closeEvent(participantCount: Int = PARTICIPANT_COUNT) =
        eventCloseService.closeEvent(GROUP_ID, EVENT_ID, OWNER_ID, participantCount)

    private fun verifyClosePortsNotCalled() {
        verify(exactly = 0) { pendingSpendingCountProvider.getPendingSpendingCount(any()) }
        verify(exactly = 0) { budgetAdditionRepository.sumAmountByEventId(any()) }
        verify(exactly = 0) { approvedSpendingTotalProvider.getApprovedSpendingTotal(any()) }
        verify(exactly = 0) { eventSettlementSnapshotRecorder.record(any(), any()) }
        verify(exactly = 0) { reportGenerationRequester.requestReportGeneration(any()) }
        assertThat(TransactionSynchronizationManager.getSynchronizations()).isEmpty()
    }

    private fun event(id: Long): Event = Event.create(
        groupId = GROUP_ID,
        title = "여름 MT",
        description = null,
        startAt = LocalDateTime.of(2026, 8, 28, 10, 0),
        endAt = LocalDateTime.of(2026, 8, 30, 12, 0),
        initialBudget = 500_000L,
    ).also { assignId(it, id) }

    private fun closedEvent(id: Long): Event = event(id).also { it.close(PARTICIPANT_COUNT) }

    private fun assignId(event: Event, id: Long) {
        Event::class.java.getDeclaredField("id").apply {
            isAccessible = true
            set(event, id)
        }
    }

    companion object {
        private const val GROUP_ID = 1L
        private const val OWNER_ID = 10L
        private const val EVENT_ID = 100L
        private const val PARTICIPANT_COUNT = 3
    }
}
