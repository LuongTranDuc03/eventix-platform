package com.eventix.common.ratelimit;

import com.eventix.common.exception.AppException;
import com.eventix.common.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RateLimiterServiceTest {

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    @InjectMocks
    private RateLimiterService rateLimiterService;

    @Test
    void checkLimit_FirstRequestSetsExpireAndPasses() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.increment("rate_limit:transfer_lookup:1")).thenReturn(1L);

        assertThatCode(() -> rateLimiterService.checkLimit("transfer_lookup:1", 10, Duration.ofMinutes(1)))
                .doesNotThrowAnyException();

        verify(stringRedisTemplate).expire("rate_limit:transfer_lookup:1", Duration.ofMinutes(1));
    }

    @Test
    void checkLimit_ExceedingMaxRequestsThrows429() {
        when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
        when(valueOperations.increment("rate_limit:transfer_lookup:1")).thenReturn(11L);
        when(stringRedisTemplate.getExpire("rate_limit:transfer_lookup:1")).thenReturn(45L);

        assertThatThrownBy(() -> rateLimiterService.checkLimit("transfer_lookup:1", 10, Duration.ofMinutes(1)))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.RATE_LIMIT_EXCEEDED);
    }
}

