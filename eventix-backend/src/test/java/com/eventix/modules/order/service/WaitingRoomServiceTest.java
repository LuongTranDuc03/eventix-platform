package com.eventix.modules.order.service;

import com.eventix.common.exception.AppException;
import com.eventix.common.exception.ErrorCode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.DefaultTypedTuple;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.data.redis.core.ZSetOperations.TypedTuple;

import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class WaitingRoomServiceTest {

    @Mock
    private RedisTemplate<String, Object> redisTemplate;

    @Mock
    private ZSetOperations<String, Object> zSetOperations;

    @Mock
    private ValueOperations<String, Object> valueOperations;

    @InjectMocks
    private WaitingRoomService waitingRoomService;

    @BeforeEach
    void setUp() {
        lenient().when(redisTemplate.opsForZSet()).thenReturn(zSetOperations);
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);
    }

    @Test
    @DisplayName("Chưa vào hàng đợi mà gọi lấy passToken -> Ném FORBIDDEN (chặn đi tắt)")
    void generatePassToken_NotInQueue_ThrowsForbidden() {
        when(valueOperations.get("event:token:1:5")).thenReturn(null);
        when(zSetOperations.rank("event:queue:1", "5")).thenReturn(null);

        assertThatThrownBy(() -> waitingRoomService.generatePassToken(1L, 5L, false))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.FORBIDDEN);

        verify(valueOperations, never()).set(anyString(), any(), anyLong(), any());
    }

    @Test
    @DisplayName("Đứng sau vị trí xả van (rank >= 10) -> Ném FORBIDDEN yêu cầu chờ tiếp")
    void generatePassToken_RankTooFar_ThrowsForbidden() {
        when(valueOperations.get("event:token:1:5")).thenReturn(null);
        when(zSetOperations.rank("event:queue:1", "5")).thenReturn(15L);

        assertThatThrownBy(() -> waitingRoomService.generatePassToken(1L, 5L, false))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.FORBIDDEN);

        verify(valueOperations, never()).set(anyString(), any(), anyLong(), any());
    }

    @Test
    @DisplayName("Đứng trong top đầu hàng đợi (rank < 10) -> Cấp passToken và xóa khỏi ZSET")
    void generatePassToken_InTopQueue_Success() {
        when(valueOperations.get("event:token:1:5")).thenReturn(null);
        when(zSetOperations.rank("event:queue:1", "5")).thenReturn(0L);

        String token = waitingRoomService.generatePassToken(1L, 5L, false);

        assertThat(token).isNotBlank();
        verify(valueOperations).set(eq("event:token:1:5"), eq(token), eq(15L), eq(TimeUnit.MINUTES));
        verify(zSetOperations).remove("event:queue:1", "5");
    }

    @Test
    @DisplayName("Scheduler đã xả van cấp sẵn token -> Trả về lại token cũ kể cả khi đã pop khỏi ZSET")
    void generatePassToken_AlreadyIssuedByScheduler_ReturnsExistingToken() {
        when(valueOperations.get("event:token:1:5")).thenReturn("pre-issued-token");

        String token = waitingRoomService.generatePassToken(1L, 5L, false);

        assertThat(token).isEqualTo("pre-issued-token");
        verify(zSetOperations, never()).rank(anyString(), any());
        verify(valueOperations, never()).set(anyString(), any(), anyLong(), any());
    }

    @Test
    @DisplayName("Admin override -> Cấp trực tiếp passToken mà không cần kiểm tra hàng đợi")
    void generatePassToken_AdminOverride_Success() {
        when(valueOperations.get("event:token:1:5")).thenReturn(null);

        String token = waitingRoomService.generatePassToken(1L, 5L, true);

        assertThat(token).isNotBlank();
        verify(valueOperations).set(eq("event:token:1:5"), eq(token), eq(15L), eq(TimeUnit.MINUTES));
    }

    @Test
    @DisplayName("Xả van batch bốc top N user từ ZSET và cấp token qua setIfAbsent")
    void releaseNextUsers_PopsFromZSetAndIssuesTokens() {
        Set<TypedTuple<Object>> popped = Set.of(
                new DefaultTypedTuple<>("11", 1000.0),
                new DefaultTypedTuple<>("12", 1001.0)
        );
        when(zSetOperations.popMin("event:queue:1", 10)).thenReturn(popped);

        int count = waitingRoomService.releaseNextUsers(1L, 10);

        assertThat(count).isEqualTo(2);
        verify(valueOperations).setIfAbsent(eq("event:token:1:11"), anyString(), eq(15L), eq(TimeUnit.MINUTES));
        verify(valueOperations).setIfAbsent(eq("event:token:1:12"), anyString(), eq(15L), eq(TimeUnit.MINUTES));
    }

    @Test
    @DisplayName("consumePassToken xóa key token trên Redis")
    void consumePassToken_DeletesTokenKey() {
        waitingRoomService.consumePassToken(1L, 5L);

        verify(redisTemplate).delete("event:token:1:5");
    }
}

