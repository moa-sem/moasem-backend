package com.moasem.backend.domain.event.controller

import com.moasem.backend.domain.auth.entity.User
import com.moasem.backend.domain.auth.repository.UserRepository
import com.moasem.backend.domain.event.entity.Event
import com.moasem.backend.domain.event.repository.EventRepository
import com.moasem.backend.domain.group.entity.Group
import com.moasem.backend.domain.group.entity.GroupMember
import com.moasem.backend.domain.group.entity.GroupRole
import com.moasem.backend.domain.group.entity.GroupStatus
import com.moasem.backend.domain.group.repository.GroupMemberRepository
import com.moasem.backend.domain.group.repository.GroupRepository
import com.moasem.backend.global.security.JwtProvider
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.test.context.ActiveProfiles
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.time.LocalDateTime
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * 실제 서버를 띄워 HTTP로 스트림을 받는다.
 *
 * 보안 필터(비동기 재디스패치), 커밋 뒤 이벤트 리스너, SSE 직렬화가 함께 맞물려야 동작하는 기능이라
 * 목으로 나눠 검사하면 정작 깨지는 지점을 놓친다.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class BudgetStreamIntegrationTest {

    @LocalServerPort
    private var port: Int = 0

    @Autowired private lateinit var userRepository: UserRepository
    @Autowired private lateinit var groupRepository: GroupRepository
    @Autowired private lateinit var groupMemberRepository: GroupMemberRepository
    @Autowired private lateinit var eventRepository: EventRepository
    @Autowired private lateinit var jwtProvider: JwtProvider

    private val http = HttpClient.newHttpClient()
    private var groupId = 0L
    private var eventId = 0L
    private var ownerId = 0L

    @BeforeEach
    fun setUp() {
        val owner = userRepository.save(User(googleSub = UUID.randomUUID().toString(), email = "o@x.com", name = "모임장", profileImageUrl = null))
        ownerId = owner.id!!
        val group = groupRepository.save(
            Group(groupHostId = ownerId, groupName = "동아리", joinCode = UUID.randomUUID().toString().take(8), groupStatus = GroupStatus.ACTIVE),
        )
        groupId = group.id!!
        groupMemberRepository.save(GroupMember(group = group, user = owner, role = GroupRole.OWNER))
        eventId = eventRepository.save(
            Event.create(groupId, "겨울 MT", null, LocalDateTime.now(), LocalDateTime.now().plusDays(1), 500_000),
        ).id!!
    }

    @Test
    fun `연결하면 현재 예산을 받고, 추가 예산이 커밋되면 바뀐 예산을 받는다`() {
        val messages = openStream(jwtProvider.createAccessToken(ownerId))

        val initial = messages.poll(5, TimeUnit.SECONDS)
        assertThat(initial).contains("\"totalBudget\":500000", "\"change\":null")

        val add = http.send(
            HttpRequest.newBuilder(URI("http://localhost:$port/api/v1/groups/$groupId/events/$eventId/budget-additions"))
                .header("Authorization", "Bearer ${jwtProvider.createAccessToken(ownerId)}")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""{"amount":100000,"reason":"회비 추가"}"""))
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )
        assertThat(add.statusCode()).isEqualTo(201)

        val changed = messages.poll(5, TimeUnit.SECONDS)
        assertThat(changed).contains("\"totalBudget\":600000", "\"type\":\"BUDGET_ADDED\"", "\"amount\":100000", "\"actorName\":\"모임장\"")
    }

    @Test
    fun `구성원이 아니면 스트림을 열 수 없다`() {
        val stranger = userRepository.save(User(googleSub = UUID.randomUUID().toString(), email = "s@x.com", name = "외부인", profileImageUrl = null))

        val response = http.send(streamRequest(jwtProvider.createAccessToken(stranger.id!!)), HttpResponse.BodyHandlers.ofString())

        assertThat(response.statusCode()).isEqualTo(403)
        assertThat(response.body()).contains("NOT_GROUP_MEMBER")
    }

    /** `budget` 이벤트의 data 줄만 모은다. 하트비트 주석은 거른다. */
    private fun openStream(token: String): LinkedBlockingQueue<String> {
        val queue = LinkedBlockingQueue<String>()
        val response = http.send(streamRequest(token), HttpResponse.BodyHandlers.ofLines())
        assertThat(response.statusCode()).isEqualTo(200)
        assertThat(response.headers().firstValue("Content-Type").orElse("")).startsWith("text/event-stream")
        thread(isDaemon = true) {
            // 테스트가 끝나 서버가 닫으면 읽기가 끊긴다. 정상 종료다.
            runCatching { response.body().filter { it.startsWith("data:") }.forEach { queue += it.removePrefix("data:") } }
        }
        return queue
    }

    private fun streamRequest(token: String) =
        HttpRequest.newBuilder(URI("http://localhost:$port/api/v1/groups/$groupId/events/$eventId/budget-stream"))
            .header("Authorization", "Bearer $token")
            .header("Accept", "text/event-stream, application/json")
            .timeout(Duration.ofSeconds(10))
            .GET()
            .build()
}
