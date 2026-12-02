package com.moasem.backend.domain.event.service

import com.moasem.backend.domain.event.dto.BudgetStreamPayload
import com.moasem.backend.domain.event.entity.Event
import com.moasem.backend.domain.event.repository.BudgetAdditionRepository
import com.moasem.backend.domain.event.repository.EventRepository
import com.moasem.backend.domain.event.service.port.ApprovedSpendingTotalProvider
import com.moasem.backend.domain.event.service.port.GroupAccessProvider
import com.moasem.backend.domain.event.service.port.PendingSpendingCountProvider
import com.moasem.backend.domain.event.service.port.UserNameProvider
import com.moasem.backend.global.error.BusinessException
import com.moasem.backend.global.error.ErrorCode
import com.moasem.backend.global.realtime.BudgetChangedEvent
import org.slf4j.LoggerFactory
import org.springframework.context.event.ContextClosedEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.event.TransactionalEventListener
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 행사 예산 실시간 스트림(SSE).
 *
 * 예산이 바뀌면 그 행사 화면을 열어 둔 모든 구성원에게 최신 수치를 밀어 준다.
 * 변화량(delta)이 아니라 스냅샷 전체를 보낸다. 중간 메시지를 놓친 클라이언트도 다음 메시지 하나로
 * 정확한 값을 갖게 되고, 재연결 시 맞춰 볼 상태가 필요 없다.
 *
 * ponytail: 구독자를 이 서버 메모리에만 둔다. EC2 한 대라 충분하다. 서버를 여러 대로 늘리면
 * [onBudgetChanged]가 Redis Pub/Sub으로 발행하고 각 서버가 구독해 자기 구독자에게 보내도록 바꾼다.
 */
@Service
class BudgetStreamService(
    private val eventRepository: EventRepository,
    private val budgetAdditionRepository: BudgetAdditionRepository,
    private val groupAccessProvider: GroupAccessProvider,
    private val approvedSpendingTotalProvider: ApprovedSpendingTotalProvider,
    private val pendingSpendingCountProvider: PendingSpendingCountProvider,
    private val userNameProvider: UserNameProvider,
) {

    private val log = LoggerFactory.getLogger(javaClass)

    private val subscribers = ConcurrentHashMap<Long, CopyOnWriteArraySet<SseEmitter>>()

    /**
     * 전송 전용 스레드.
     *
     * 승인 요청 스레드에서 직접 보내면, 응답이 느린 구독자 하나 때문에 승인 API 응답까지 늦어진다.
     * 하트비트도 같은 스레드에서 보내 한 연결에 두 스레드가 동시에 쓰지 않게 한다.
     */
    private val sender = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "budget-stream").apply { isDaemon = true }
    }

    init {
        // 오래 조용한 연결은 중간 장비나 클라이언트(안드로이드 OkHttp 등)가 끊는다. 주석 한 줄로 깨워 둔다.
        sender.scheduleAtFixedRate(::sendHeartbeat, HEARTBEAT.seconds, HEARTBEAT.seconds, TimeUnit.SECONDS)
    }

    @Transactional(readOnly = true)
    fun subscribe(groupId: Long, eventId: Long, currentUserId: Long): SseEmitter {
        if (!groupAccessProvider.existsGroup(groupId)) throw BusinessException(ErrorCode.GROUP_NOT_FOUND)
        if (!groupAccessProvider.isMember(groupId, currentUserId)) throw BusinessException(ErrorCode.NOT_GROUP_MEMBER)
        val event = eventRepository.findByIdAndGroupIdAndDeletedAtIsNull(eventId, groupId)
            ?: throw BusinessException(ErrorCode.EVENT_NOT_FOUND)

        val emitter = SseEmitter(TIMEOUT.toMillis())
        // 마지막 구독자가 빠지며 집합이 지워지는 것과 겹쳐도 사라진 집합에 들어가지 않도록 한 번에 처리한다.
        subscribers.compute(eventId) { _, set -> (set ?: CopyOnWriteArraySet()).apply { add(emitter) } }
        val remove = { removeSubscriber(eventId, emitter) }
        emitter.onCompletion(remove)
        emitter.onTimeout(remove)
        emitter.onError { remove() }

        // 연결 직후 현재 값을 바로 준다. 화면이 따로 조회하지 않아도 대기 건수까지 맞춰진다.
        val initial = snapshot(event, change = null)
        sender.execute { send(eventId, emitter, initial) }
        return emitter
    }

    /**
     * 예산을 바꾼 트랜잭션이 커밋된 뒤에 보낸다. 롤백된 변경을 내보내면 화면이 틀린 값을 보여 준다.
     *
     * 커밋 직후 단계라 기존 트랜잭션에 기대지 않고 새 읽기 트랜잭션을 연다.
     */
    @TransactionalEventListener
    @Transactional(propagation = Propagation.REQUIRES_NEW, readOnly = true)
    fun onBudgetChanged(changed: BudgetChangedEvent) {
        if (subscribers[changed.eventId].isNullOrEmpty()) return
        val event = eventRepository.findById(changed.eventId).orElse(null) ?: return

        val actorName = changed.actorUserId?.let { userNameProvider.findNames(listOf(it))[it] }
        val payload = snapshot(event, BudgetStreamPayload.Change(changed.type, changed.amount, actorName))
        sender.execute {
            subscribers[changed.eventId]?.forEach { send(changed.eventId, it, payload) }
        }
    }

    private fun snapshot(event: Event, change: BudgetStreamPayload.Change?): BudgetStreamPayload {
        val eventId = checkNotNull(event.id)
        val additionalBudget = budgetAdditionRepository.sumAmountByEventId(eventId)
        val approvedSpending = approvedSpendingTotalProvider.getApprovedSpendingTotal(eventId)
        return BudgetStreamPayload(
            eventId = eventId,
            status = event.status,
            totalBudget = event.calculateTotalBudget(additionalBudget),
            approvedSpending = approvedSpending,
            remainingBudget = event.calculateRemainingBudget(additionalBudget, approvedSpending),
            pendingCount = pendingSpendingCountProvider.getPendingSpendingCount(eventId),
            change = change,
        )
    }

    private fun send(eventId: Long, emitter: SseEmitter, payload: BudgetStreamPayload) {
        try {
            emitter.send(SseEmitter.event().name(EVENT_NAME).data(payload))
        } catch (e: Exception) {
            // 클라이언트가 이미 떠났다. 정리만 하고 넘어간다.
            log.debug("예산 스트림 전송 실패, 구독 해제. eventId={}", eventId, e)
            removeSubscriber(eventId, emitter)
        }
    }

    private fun sendHeartbeat() {
        subscribers.forEach { (eventId, set) ->
            set.forEach { emitter ->
                try {
                    emitter.send(SseEmitter.event().comment("ping"))
                } catch (e: Exception) {
                    removeSubscriber(eventId, emitter)
                }
            }
        }
    }

    private fun removeSubscriber(eventId: Long, emitter: SseEmitter) {
        subscribers.computeIfPresent(eventId) { _, set ->
            set -= emitter
            set.ifEmpty { null }
        }
    }

    internal fun subscriberCount(eventId: Long): Int = subscribers[eventId]?.size ?: 0

    /**
     * 종료가 시작되면 스트림부터 닫는다.
     *
     * 열린 스트림은 끝나지 않는 요청이라, 그대로 두면 graceful shutdown이 타임아웃(30초)까지 기다린다.
     * 배포마다 30초씩 멈추게 된다. 컨텍스트 종료 이벤트는 웹 서버 종료보다 먼저 오므로 여기서 닫는다.
     * 클라이언트는 끊기면 새 서버로 다시 붙는다.
     */
    @EventListener(ContextClosedEvent::class)
    fun shutdown() {
        sender.shutdownNow()
        subscribers.values.flatten().forEach { runCatching { it.complete() } }
        subscribers.clear()
    }

    companion object {
        const val EVENT_NAME = "budget"

        /** 끊기면 클라이언트가 다시 붙는다. 너무 길면 죽은 연결이 오래 남는다. */
        private val TIMEOUT = Duration.ofMinutes(30)
        private val HEARTBEAT = Duration.ofSeconds(15)
    }
}
