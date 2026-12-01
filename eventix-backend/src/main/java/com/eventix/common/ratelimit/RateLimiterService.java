package com.eventix.common.ratelimit;

import com.eventix.common.exception.AppException;
import com.eventix.common.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;

/**
 * Bộ giới hạn tần suất gọi API (Rate Limiter) dùng Redis Fixed Window.
 * Bảo vệ các endpoint nhạy cảm như transfer-lookup (chống User Enumeration)
 * và transfer request (chống spam).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class RateLimiterService {

    private final StringRedisTemplate stringRedisTemplate;

    private static final String RATE_LIMIT_PREFIX = "rate_limit:";

    public void checkLimit(String actionKey, int maxRequests, Duration window) {
        String redisKey = RATE_LIMIT_PREFIX + actionKey;
        Long currentCount = stringRedisTemplate.opsForValue().increment(redisKey);

        if (currentCount == null) {
            return;
        }

        if (currentCount == 1L) {
            stringRedisTemplate.expire(redisKey, window);
        } else {
            // Đảm bảo key luôn có TTL phòng trường hợp expire bị lỗi ở lần đầu
            Long ttl = stringRedisTemplate.getExpire(redisKey);
            if (ttl != null && ttl == -1L) {
                stringRedisTemplate.expire(redisKey, window);
            }
        }

        if (currentCount > maxRequests) {
            log.warn("🚫 [Rate Limit] Vượt ngưỡng {} req/{}s cho key [{}] (count={})",
                    maxRequests, window.toSeconds(), actionKey, currentCount);
            throw new AppException(ErrorCode.RATE_LIMIT_EXCEEDED);
        }
    }
}

