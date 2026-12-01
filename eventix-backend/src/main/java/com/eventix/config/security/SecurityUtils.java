package com.eventix.config.security;

import com.eventix.common.exception.AppException;
import com.eventix.common.exception.ErrorCode;
import com.eventix.modules.auth.repository.UserRepository;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
@RequiredArgsConstructor
public class SecurityUtils {

    private final JwtTokenProvider jwtTokenProvider;
    private final UserRepository userRepository;

    public Long extractCurrentUserId(HttpServletRequest request) {
        if (request != null) {
            String bearerToken = request.getHeader("Authorization");
            if (StringUtils.hasText(bearerToken) && bearerToken.startsWith("Bearer ")) {
                String token = bearerToken.substring(7);
                Long userId = jwtTokenProvider.extractClaims(token).get("userId", Long.class);
                if (userId != null) {
                    return userId;
                }
            }
        }

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && StringUtils.hasText(auth.getName())) {
            return userRepository.findByEmail(auth.getName())
                    .orElseThrow(() -> new AppException(ErrorCode.UNAUTHORIZED))
                    .getId();
        }

        throw new AppException(ErrorCode.UNAUTHORIZED);
    }
}

