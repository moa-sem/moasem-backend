package com.moasem.backend.domain.spending.service.adapter

import com.moasem.backend.domain.spending.service.port.PlaceCandidate
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import tools.jackson.module.kotlin.jacksonObjectMapper
import tools.jackson.module.kotlin.readValue

/** 카카오 응답 파싱. 실제 API는 호출하지 않는다. */
class KakaoPlaceSearchClientTest {

    @Test
    fun `x는 경도, y는 위도로 옮기고 도로명 주소가 없으면 지번 주소를 쓴다`() {
        val response = jacksonObjectMapper().readValue<KakaoPlaceSearchClient.KeywordSearchResponse>(
            """
            {"meta":{"total_count":2},"documents":[
              {"place_name":"다이소 강남역2호점","address_name":"서울 강남구 역삼동 822-4","road_address_name":"서울 강남구 테헤란로 109","x":"127.0289","y":"37.4985","phone":"1522-4400"},
              {"place_name":"좌표 없음","address_name":"어딘가","x":"","y":""},
              {"place_name":"지번만","address_name":"서울 중구 1-1","road_address_name":"","x":"126.9","y":"37.5"}
            ]}
            """,
        )

        assertThat(response.toCandidates()).containsExactly(
            PlaceCandidate("다이소 강남역2호점", "서울 강남구 테헤란로 109", 37.4985, 127.0289),
            PlaceCandidate("지번만", "서울 중구 1-1", 37.5, 126.9),
        )
    }
}
