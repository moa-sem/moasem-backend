package com.moasem.backend.domain.assistant.service.adapter

import com.moasem.backend.domain.assistant.service.AssistantService
import com.moasem.backend.domain.assistant.service.port.AssistantAudio
import com.moasem.backend.domain.assistant.service.port.AssistantTurn
import com.moasem.backend.domain.report.service.adapter.ai.GeminiProperties
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.util.Base64

/**
 * 실제 Gemini로 function calling 루프를 돌린다.
 *
 * 모델이 도구를 고르고, 결과를 받아 최종 답을 내는 왕복이 실제 API에서 깨지지 않는지 본다.
 * thoughtSignature 같은 필드는 실제 응답에서만 나타나 목으로는 확인할 수 없다.
 *
 *     GEMINI_MANUAL_TEST=true ./gradlew test --tests "*GeminiAssistantAiClientManualTest*"
 */
@EnabledIfEnvironmentVariable(named = "GEMINI_MANUAL_TEST", matches = "true")
@EnabledIfEnvironmentVariable(named = "GEMINI_API_KEY", matches = ".+")
class GeminiAssistantAiClientManualTest {

    private val client = GeminiAssistantAiClient(GeminiProperties(apiKey = System.getenv("GEMINI_API_KEY")))

    @Test
    fun `도구로 조회한 금액을 인용해 답한다`() {
        val calls = mutableListOf<String>()

        val answer = client.chat(
            systemInstruction = """
                너는 모임 회계 비서다. 금액은 반드시 도구로 조회한 값만 말한다.
                행사 목록: id=7 "겨울 MT"
            """.trimIndent(),
            history = listOf(AssistantTurn(fromUser = true, text = "겨울 MT 식비 얼마 썼어?")),
            audio = null,
            tools = AssistantService.TOOLS,
            execute = { name, args ->
                calls += "$name$args"
                mapOf(
                    "totalBudget" to 500_000,
                    "approvedSpending" to 324_000,
                    "approvedByTag" to listOf(mapOf("tag" to "식비", "amount" to 324_000, "count" to 4)),
                )
            },
        )

        println("\n===== 도구 호출 =====\n$calls\n===== 답변 =====\n$answer\n")

        assertThat(calls).anyMatch { it.startsWith("get_event_summary") }
        assertThat(answer).containsAnyOf("32만 4천", "324,000")
    }

    /**
     * 앱이 녹음하는 m4a를 그대로 보내 지출 초안 도구가 불리는지 본다.
     * macOS라면 `say -v Yuna -o voice.m4a --data-format=aac "어제 다이소에서 비품 이만 삼천원 썼어"`로 만든다.
     *
     *     ASSISTANT_VOICE_FILE=/path/voice.m4a GEMINI_MANUAL_TEST=true ./gradlew test --tests "*GeminiAssistantAiClientManualTest*"
     */
    @Test
    @EnabledIfEnvironmentVariable(named = "ASSISTANT_VOICE_FILE", matches = ".+")
    fun `음성으로 말한 지출을 초안 도구로 넘긴다`() {
        val calls = mutableListOf<String>()
        val voice = java.io.File(System.getenv("ASSISTANT_VOICE_FILE")).readBytes()

        val answer = client.chat(
            systemInstruction = """
                너는 모임 회계 비서다. 오늘 날짜: 2026-12-02. 사용자가 지출을 말하면 draft_spending을 호출한다.
            """.trimIndent(),
            history = listOf(AssistantTurn(fromUser = true, text = "")),
            audio = AssistantAudio("audio/m4a", Base64.getEncoder().encodeToString(voice)),
            tools = AssistantService.TOOLS,
            execute = { name, args ->
                calls += "$name$args"
                mapOf("result" to "초안을 띄웠다.")
            },
        )

        println("\n===== 도구 호출 =====\n$calls\n===== 답변 =====\n$answer\n")

        val draft = calls.single { it.startsWith("draft_spending") }
        assertThat(draft).contains("23000", "2026-12-01", "SUPPLIES")
    }
}
