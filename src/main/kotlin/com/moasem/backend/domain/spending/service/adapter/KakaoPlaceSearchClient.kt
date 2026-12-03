package com.moasem.backend.domain.spending.service.adapter

import com.moasem.backend.domain.spending.service.port.PlaceCandidate
import com.moasem.backend.domain.spending.service.port.PlaceSearchClient
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import java.time.Duration

/**
 * 카카오 로컬 키워드 검색으로 장소 후보를 찾는다.
 *
 * 국내 상호 검색은 카카오가 구글보다 정확하다. 앱이 띄우는 지도도 카카오라 좌표계가 같다.
 * REST 키는 비밀값이라 앱에서 직접 부르지 않고 서버가 대신 호출한다.
 *
 * 키가 없으면 등록되지 않고 [com.moasem.backend.global.stub.LocalPortStubs]의 스텁이 쓰인다.
 */
@ConditionalOnExpression("!'\${moasem.kakao.rest-api-key:}'.isEmpty()")
@EnableConfigurationProperties(KakaoProperties::class)
@Component
class KakaoPlaceSearchClient(properties: KakaoProperties) : PlaceSearchClient {

    private val restClient: RestClient = RestClient.builder()
        .baseUrl(properties.baseUrl)
        .requestFactory(
            SimpleClientHttpRequestFactory().apply {
                setConnectTimeout(properties.timeout)
                setReadTimeout(properties.timeout)
            },
        )
        .defaultHeader("Authorization", "KakaoAK ${properties.restApiKey}")
        .build()

    override fun search(query: String): List<PlaceCandidate> =
        restClient.get()
            .uri { it.path("/v2/local/search/keyword.json").queryParam("query", query).queryParam("size", SIZE).build() }
            .retrieve()
            .body(KeywordSearchResponse::class.java)
            ?.toCandidates()
            .orEmpty()

    internal data class KeywordSearchResponse(val documents: List<Document> = emptyList()) {

        /** 좌표가 깨진 항목은 지도에 찍을 수 없으니 버린다. */
        fun toCandidates() = documents.mapNotNull { doc ->
            PlaceCandidate(
                name = doc.place_name,
                address = doc.road_address_name.ifBlank { doc.address_name },
                latitude = doc.y.toDoubleOrNull() ?: return@mapNotNull null,
                longitude = doc.x.toDoubleOrNull() ?: return@mapNotNull null,
            )
        }
    }

    /** 카카오 응답 필드 이름을 그대로 쓴다. x가 경도, y가 위도다. */
    @Suppress("PropertyName")
    internal data class Document(
        val place_name: String = "",
        val address_name: String = "",
        val road_address_name: String = "",
        val x: String = "",
        val y: String = "",
    )

    companion object {
        private const val SIZE = 5
    }
}

/** [restApiKey]는 환경변수 `KAKAO_REST_API_KEY`에서만 들어온다. */
@ConfigurationProperties(prefix = "moasem.kakao")
data class KakaoProperties(
    val restApiKey: String = "",
    val baseUrl: String = "https://dapi.kakao.com",
    val timeout: Duration = Duration.ofSeconds(3),
) {
    /** data class 기본 toString이 키를 로그에 남기지 않도록 가린다. */
    override fun toString() =
        "KakaoProperties(restApiKey=${if (restApiKey.isBlank()) "없음" else "설정됨"}, baseUrl=$baseUrl, timeout=$timeout)"
}
