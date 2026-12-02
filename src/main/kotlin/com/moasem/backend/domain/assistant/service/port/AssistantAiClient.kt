package com.moasem.backend.domain.assistant.service.port

/**
 * 도구를 쓸 줄 아는 대화형 AI.
 *
 * 모델은 수치를 직접 만들지 않는다. 필요한 값은 [AssistantTool]을 호출해 받아 가고,
 * 도구는 서비스 계층을 그대로 거치므로 권한 검증도 일반 API와 같다.
 * 호출 순서와 반복(function calling 루프)은 구현체가 책임진다.
 */
fun interface AssistantAiClient {

    /**
     * @param history 이전 대화. 마지막 항목이 이번 사용자 발화다.
     * @param audio 이번 발화에 붙은 음성. 있으면 마지막 사용자 발화와 함께 보낸다.
     * @param execute 모델이 고른 도구를 실행한다. 결과는 모델에게 그대로 돌려준다.
     * @return 모델의 최종 답변
     * @throws AssistantAiException 호출 실패, 빈 응답, 도구 호출 횟수 초과
     */
    fun chat(
        systemInstruction: String,
        history: List<AssistantTurn>,
        audio: AssistantAudio?,
        tools: List<AssistantTool>,
        execute: (name: String, args: Map<String, Any?>) -> Map<String, Any?>,
    ): String
}

data class AssistantTurn(val fromUser: Boolean, val text: String)

data class AssistantAudio(val mimeType: String, val base64Data: String)

/** [parameters]는 OpenAPI 스키마 부분집합이다. Gemini functionDeclarations 형식과 같다. */
data class AssistantTool(
    val name: String,
    val description: String,
    val parameters: Map<String, Any?>,
)

class AssistantAiException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)
