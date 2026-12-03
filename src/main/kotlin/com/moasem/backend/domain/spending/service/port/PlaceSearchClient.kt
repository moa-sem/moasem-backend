package com.moasem.backend.domain.spending.service.port

/**
 * 상호명으로 장소 후보를 찾는다. 지출 신청 폼에서 사용자가 고를 목록을 만든다.
 *
 * 체인점은 지점이 많아 첫 결과가 맞는다는 보장이 없다. 그래서 자동으로 저장하지 않고
 * 후보만 돌려주며, 무엇을 저장할지는 사용자가 정한다.
 */
fun interface PlaceSearchClient {

    /** 찾지 못하면 빈 목록. 호출 자체가 실패하면 예외를 던진다. */
    fun search(query: String): List<PlaceCandidate>
}

data class PlaceCandidate(
    val name: String,
    val address: String,
    val latitude: Double,
    val longitude: Double,
)
