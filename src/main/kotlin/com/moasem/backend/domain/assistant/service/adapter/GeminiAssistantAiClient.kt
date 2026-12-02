package com.moasem.backend.domain.assistant.service.adapter

import com.moasem.backend.domain.assistant.service.port.AssistantAiClient
import com.moasem.backend.domain.assistant.service.port.AssistantAiException
import com.moasem.backend.domain.assistant.service.port.AssistantAudio
import com.moasem.backend.domain.assistant.service.port.AssistantTool
import com.moasem.backend.domain.assistant.service.port.AssistantTurn
import com.moasem.backend.domain.report.service.adapter.ai.GeminiProperties
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.core.ParameterizedTypeReference
import org.springframework.http.MediaType
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException

/**
 * Gemini function calling으로 대화한다.
 *
 * 요청·응답을 data class가 아니라 Map으로 다룬다. 모델 응답의 part에는 functionCall 외에
 * thoughtSignature 같은 필드가 붙어 오는데, 다음 요청에 **그대로** 돌려보내야 모델이 앞선
 * 추론을 이어 간다. 타입으로 매핑하면 모르는 필드가 떨어져 나가 루프가 깨진다.
 *
 * 키가 없으면 등록되지 않고 [com.moasem.backend.global.stub.LocalPortStubs]의 스텁이 쓰인다.
 *
 * **모임의 행사·지출 내역(신청자 이름 포함)과 사용자 음성이 Gemini로 나간다.**
 */
@ConditionalOnExpression("!'\${moasem.ai.gemini.api-key:}'.isEmpty()")
@EnableConfigurationProperties(GeminiProperties::class)
@Component
class GeminiAssistantAiClient(
    private val properties: GeminiProperties,
) : AssistantAiClient {

    private val log = LoggerFactory.getLogger(javaClass)

    private val restClient: RestClient = RestClient.builder()
        .baseUrl(properties.baseUrl)
        .requestFactory(
            SimpleClientHttpRequestFactory().apply {
                setConnectTimeout(properties.connectTimeout)
                setReadTimeout(properties.timeout)
            },
        )
        .defaultHeader(API_KEY_HEADER, properties.apiKey)
        .build()

    override fun chat(
        systemInstruction: String,
        history: List<AssistantTurn>,
        audio: AssistantAudio?,
        tools: List<AssistantTool>,
        execute: (name: String, args: Map<String, Any?>) -> Map<String, Any?>,
    ): String {
        val contents = toContents(history, audio)
        val toolsBody = listOf(
            mapOf("functionDeclarations" to tools.map {
                mapOf("name" to it.name, "description" to it.description, "parameters" to it.parameters)
            }),
        )

        repeat(MAX_ROUNDS) {
            val modelContent = generate(systemInstruction, contents, toolsBody)
            val parts = modelContent.partList()
            val calls = parts.mapNotNull { it["functionCall"].asMap() }

            if (calls.isEmpty()) {
                return parts.mapNotNull { it["text"] as? String }
                    .joinToString("")
                    .trim()
                    .ifBlank { throw AssistantAiException("AI 비서 응답이 비어 있습니다.") }
            }

            contents += modelContent
            contents += mapOf(
                "role" to "user",
                "parts" to calls.map { call ->
                    val name = call["name"] as? String ?: ""
                    val args = call["args"].asMap() ?: emptyMap()
                    mapOf(
                        "functionResponse" to buildMap {
                            call["id"]?.let { put("id", it) }
                            put("name", name)
                            put("response", execute(name, args))
                        },
                    )
                },
            )
        }
        throw AssistantAiException("도구 호출이 너무 많아 응답을 끝내지 못했습니다.")
    }

    private fun generate(
        systemInstruction: String,
        contents: List<Map<String, Any?>>,
        tools: List<Map<String, Any?>>,
    ): Map<String, Any?> {
        val response = try {
            restClient.post()
                .uri("/v1beta/models/{model}:generateContent", properties.model)
                .contentType(MediaType.APPLICATION_JSON)
                .body(
                    mapOf(
                        "systemInstruction" to mapOf("parts" to listOf(mapOf("text" to systemInstruction))),
                        "contents" to contents,
                        "tools" to tools,
                        // 회계 질의라 답이 매번 흔들리면 안 된다.
                        "generationConfig" to mapOf("temperature" to TEMPERATURE),
                    ),
                )
                .retrieve()
                .body(object : ParameterizedTypeReference<Map<String, Any?>>() {})
        } catch (e: RestClientException) {
            // 예외 메시지에 요청 본문(대화·음성)이 섞여 나갈 수 있어 그대로 노출하지 않는다.
            log.warn("Gemini 비서 호출 실패. model={}", properties.model, e)
            throw AssistantAiException("AI 비서 요청에 실패했습니다.", e)
        }

        // 안전 필터에 걸리면 candidates가 비거나 content 없이 온다.
        return (response?.get("candidates") as? List<*>)
            ?.firstOrNull().asMap()
            ?.get("content").asMap()
            ?: throw AssistantAiException("AI 비서 응답이 비어 있습니다.")
    }

    /** Gemini는 user로 시작해야 한다. 앞쪽의 비서 발화(인사말 등)는 버린다. */
    private fun toContents(history: List<AssistantTurn>, audio: AssistantAudio?): MutableList<Map<String, Any?>> {
        val turns = history.dropWhile { !it.fromUser }
        return turns.mapIndexed { index, turn ->
            val parts = buildList {
                if (turn.text.isNotBlank()) add(mapOf("text" to turn.text))
                if (audio != null && index == turns.lastIndex) {
                    add(mapOf("inlineData" to mapOf("mimeType" to audio.mimeType, "data" to audio.base64Data)))
                }
            }
            mapOf<String, Any?>("role" to if (turn.fromUser) "user" else "model", "parts" to parts)
        }.filter { (it["parts"] as List<*>).isNotEmpty() }.toMutableList()
    }

    private fun Map<String, Any?>.partList(): List<Map<String, Any?>> =
        (this["parts"] as? List<*>)?.mapNotNull { it.asMap() } ?: emptyList()

    @Suppress("UNCHECKED_CAST")
    private fun Any?.asMap(): Map<String, Any?>? = this as? Map<String, Any?>

    companion object {
        private const val API_KEY_HEADER = "x-goog-api-key"
        private const val TEMPERATURE = 0.2

        /** 비교 질문도 조회 두세 번이면 끝난다. 여유를 두되 루프 폭주는 막는다. */
        private const val MAX_ROUNDS = 5
    }
}
