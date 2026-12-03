package com.moasem.backend.domain.spending.dto

import com.moasem.backend.domain.spending.entity.EvidenceType
import com.moasem.backend.domain.spending.entity.Spending
import com.moasem.backend.domain.spending.entity.SpendingStatus
import com.moasem.backend.domain.spending.entity.SpendingTag
import com.moasem.backend.domain.spending.service.port.PlaceCandidate
import io.swagger.v3.oas.annotations.media.Schema
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

@Schema(description = "지출 상세")
data class SpendingDetailResponse(
    val spendingId: Long,
    val eventId: Long,
    val applicantUserId: Long,
    val amount: Long,
    val spentOn: LocalDate,
    @field:Schema(type = "string", example = "13:20:00", nullable = true)
    val spentTime: LocalTime?,
    val reason: String,
    val tag: SpendingTag,
    @field:Schema(description = "태그 한글 라벨", example = "식비")
    val tagLabel: String,
    val otherDetail: String?,
    @field:Schema(nullable = true)
    val place: PlaceResponse?,
    @field:Schema(description = "온라인 결제 여부")
    val online: Boolean,
    @field:Schema(description = "증빙 종류. 증빙 없이 신청했으면 null", nullable = true)
    val evidenceType: EvidenceType?,
    val status: SpendingStatus,
    val processedByUserId: Long?,
    val rejectionReason: String?,
    val processedAt: LocalDateTime?,
    val createdAt: LocalDateTime?,
) {
    companion object {
        /**
         * 응답에 [Spending.evidenceStorageKey]를 담지 않는다.
         *
         * 저장 키가 노출되면 증빙 조회 API의 권한 검증을 우회할 실마리가 된다.
         * 증빙 이미지는 별도 URL 발급 API로만 접근한다. 빠진 필드가 아니라 뺀 필드다.
         */
        fun from(spending: Spending): SpendingDetailResponse = SpendingDetailResponse(
            spendingId = spending.requireId(),
            eventId = spending.eventId,
            applicantUserId = spending.applicantUserId,
            amount = spending.amount,
            spentOn = spending.spentOn,
            spentTime = spending.spentTime,
            reason = spending.reason,
            tag = spending.tag,
            tagLabel = spending.tag.label,
            otherDetail = spending.otherDetail,
            place = spending.place?.let(PlaceResponse::from),
            online = spending.online,
            evidenceType = spending.evidenceType,
            status = spending.status,
            processedByUserId = spending.processedByUserId,
            rejectionReason = spending.rejectionReason,
            processedAt = spending.processedAt,
            createdAt = spending.createdAt,
        )
    }
}

@Schema(description = "지출 목록 항목")
data class SpendingListResponse(
    val spendingId: Long,
    val applicantUserId: Long,
    @field:Schema(description = "신청자 이름. 탈퇴한 사용자는 대체 표기가 들어간다", example = "김소담")
    val applicantName: String,
    val amount: Long,
    val spentOn: LocalDate,
    val reason: String,
    val tag: SpendingTag,
    @field:Schema(description = "태그 한글 라벨", example = "식비")
    val tagLabel: String,
    val status: SpendingStatus,
    val createdAt: LocalDateTime?,
) {
    companion object {
        /** 탈퇴한 사용자의 지출이 남아 있을 수 있다. 그 한 건 때문에 목록 전체가 실패하지는 않는다. */
        const val UNKNOWN_APPLICANT_NAME = "탈퇴한 사용자"

        fun from(spending: Spending, applicantName: String?): SpendingListResponse = SpendingListResponse(
            spendingId = spending.requireId(),
            applicantUserId = spending.applicantUserId,
            applicantName = applicantName ?: UNKNOWN_APPLICANT_NAME,
            amount = spending.amount,
            spentOn = spending.spentOn,
            reason = spending.reason,
            tag = spending.tag,
            tagLabel = spending.tag.label,
            status = spending.status,
            createdAt = spending.createdAt,
        )
    }
}

@Schema(description = "지출 장소")
data class PlaceResponse(
    val name: String,
    val latitude: Double,
    val longitude: Double,
) {
    companion object {
        fun from(place: Spending.Place) = PlaceResponse(place.name, place.latitude, place.longitude)
    }
}

@Schema(description = "장소 검색 결과 한 건")
data class PlaceSearchResponse(
    val name: String,
    @field:Schema(description = "도로명 주소. 없으면 지번 주소", example = "서울 강남구 테헤란로 109")
    val address: String,
    val latitude: Double,
    val longitude: Double,
) {
    companion object {
        fun from(candidate: PlaceCandidate) =
            PlaceSearchResponse(candidate.name, candidate.address, candidate.latitude, candidate.longitude)
    }
}

@Schema(description = "행사 지출 동선")
data class SpendingRouteResponse(
    @field:Schema(description = "장소가 있는 지출. 결제 순서대로 이어 지도에 그린다.")
    val points: List<SpendingRoutePointResponse>,
    @field:Schema(description = "장소가 없는 지출(온라인 결제 등). 지도 밖에 목록으로만 보여 준다.")
    val unplaced: List<SpendingRoutePointResponse>,
)

@Schema(description = "지출 동선의 한 지점. 시간순으로 이어 지도에 그린다.")
data class SpendingRoutePointResponse(
    val spendingId: Long,
    @field:Schema(description = "신청자 이름", example = "김소담")
    val applicantName: String,
    val amount: Long,
    val spentOn: LocalDate,
    @field:Schema(type = "string", example = "13:20:00", nullable = true)
    val spentTime: LocalTime?,
    val reason: String,
    val tagLabel: String,
    val status: SpendingStatus,
    @field:Schema(description = "unplaced 목록에서는 null", nullable = true)
    val place: PlaceResponse?,
    @field:Schema(description = "온라인 결제 여부. unplaced에서 false면 장소를 적지 않은 매장 결제다.")
    val online: Boolean,
) {
    companion object {
        fun from(spending: Spending, applicantName: String?) = SpendingRoutePointResponse(
            spendingId = spending.requireId(),
            applicantName = applicantName ?: SpendingListResponse.UNKNOWN_APPLICANT_NAME,
            amount = spending.amount,
            spentOn = spending.spentOn,
            spentTime = spending.spentTime,
            reason = spending.reason,
            tagLabel = spending.tag.label,
            status = spending.status,
            place = spending.place?.let(PlaceResponse::from),
            online = spending.online,
        )
    }
}

/** 저장 전 엔티티는 식별자가 없어 응답으로 만들 수 없다. */
private fun Spending.requireId(): Long =
    id ?: error("저장되지 않은 지출은 응답으로 변환할 수 없습니다.")

@Schema(description = "증빙 이미지 조회 URL")
data class EvidenceDownloadUrlResponse(
    @field:Schema(description = "발급된 조회 URL. 만료 전까지만 유효하다.")
    val downloadUrl: String,
    @field:Schema(description = "URL 만료 시각")
    val expiresAt: LocalDateTime,
)
