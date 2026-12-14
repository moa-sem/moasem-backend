package com.moasem.backend.domain.auth.controller

import com.moasem.backend.domain.auth.dto.response.MeResponse
import com.moasem.backend.domain.auth.repository.UserRepository
import com.moasem.backend.global.response.ApiResponse
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

// /api/v1/auth 하위는 인증 없이 열려 있어 로그인 사용자 정보는 따로 둔다.
@RestController
@RequestMapping("/api/v1/users")
class UserController(
    private val userRepository: UserRepository,
) {
    @GetMapping("/me")
    fun me(@AuthenticationPrincipal userId: Long): ApiResponse<MeResponse> {
        val user = userRepository.findById(userId).orElseThrow { NoSuchElementException("사용자를 찾을 수 없습니다.") }
        return ApiResponse.success(MeResponse(user.name, user.email, user.profileImageUrl))
    }
}
