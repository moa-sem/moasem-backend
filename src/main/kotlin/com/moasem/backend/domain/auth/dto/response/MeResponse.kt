package com.moasem.backend.domain.auth.dto.response

data class MeResponse(
    val name: String,
    val email: String,
    val profileImageUrl: String?,
)
