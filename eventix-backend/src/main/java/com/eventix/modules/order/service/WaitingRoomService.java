package com.eventix.modules.order.service;

import com.eventix.common.exception.AppException;
import com.eventix.common.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ZSetOperations.TypedTuple;
import org.springframework.stereotype.Service;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Service
@RequiredArgsConstructor
@Slf4j
public class WaitingRoomService {

    private final RedisTemplate<String, Object> redisTemplate;

    private static final String WAITING_QUEUE_PREFIX = "event:queue:";
    private static final String PASS_TOKEN_PREFIX = "event:token:";
    private static final long MAX_DIRECT_PASS_RANK = 10L;

    // 1. Khách hàng tham gia xếp hàng phòng chờ (Giữ nguyên vị trí FIFO nếu đã vào hàng đợi trước đó)
    public Long joinQueue(Long eventId, Long userId) {
        String queueKey = WAITING_QUEUE_PREFIX + eventId;
        double score = System.currentTimeMillis();

        // Dùng addIfAbsent để user refresh trang không bị đẩy xuống cuối hàng đợi
        redisTemplate.opsForZSet().addIfAbsent(queueKey, userId.toString(), score);

        // Trả về vị trí hiện tại trong hàng đợi (1-indexed)
        Long rank = redisTemplate.opsForZSet().rank(queueKey, userId.toString());
        return rank != null ? rank + 1 : 1L;
    }

    // 2. Kiểm tra vị trí của khách trong hàng đợi (0 = đã có pass token, -1 = chưa vào hàng đợi)
    public Long getQueuePosition(Long eventId, Long userId) {
        String tokenKey = PASS_TOKEN_PREFIX + eventId + ":" + userId;
        if (Boolean.TRUE.equals(redisTemplate.hasKey(tokenKey))) {
            return 0L;
        }
        String queueKey = WAITING_QUEUE_PREFIX + eventId;
        Long rank = redisTemplate.opsForZSet().rank(queueKey, userId.toString());
        return rank != null ? rank + 1 : -1L;
    }

    // 3. Cấp / lấy Token thông hành (Chặn nhảy cóc hàng đợi; Admin có quyền cấp trực tiếp)
    public String generatePassToken(Long eventId, Long userId, boolean isAdminOverride) {
        String tokenKey = PASS_TOKEN_PREFIX + eventId + ":" + userId;
        String queueKey = WAITING_QUEUE_PREFIX + eventId;

        // Nếu Scheduler xả van đã cấp sẵn token cho user -> trả về ngay
        Object existingToken = redisTemplate.opsForValue().get(tokenKey);
        if (existingToken != null) {
            redisTemplate.opsForZSet().remove(queueKey, userId.toString());
            return existingToken.toString();
        }

        if (!isAdminOverride) {
            Long rank = redisTemplate.opsForZSet().rank(queueKey, userId.toString());
            if (rank == null) {
                throw new AppException(ErrorCode.FORBIDDEN,
                        "Bạn chưa tham gia hàng đợi phòng chờ của sự kiện này");
            }
            if (rank >= MAX_DIRECT_PASS_RANK) {
                throw new AppException(ErrorCode.FORBIDDEN,
                        "Chưa đến lượt vào mua vé. Vị trí hiện tại của bạn là #" + (rank + 1));
            }
        }

        String token = UUID.randomUUID().toString();
        redisTemplate.opsForValue().set(tokenKey, token, 15, TimeUnit.MINUTES);
        redisTemplate.opsForZSet().remove(queueKey, userId.toString());
        return token;
    }

    // Overload giữ tương thích nếu caller nội bộ gọi 2 tham số
    public String generatePassToken(Long eventId, Long userId) {
        return generatePassToken(eventId, userId, false);
    }

    // 4. Worker xả van: Bốc N người đứng đầu hàng đợi Redis ZSET và cấp sẵn passToken (15 phút)
    public int releaseNextUsers(Long eventId, int batchSize) {
        if (batchSize <= 0) {
            return 0;
        }
        String queueKey = WAITING_QUEUE_PREFIX + eventId;
        Set<TypedTuple<Object>> released = redisTemplate.opsForZSet().popMin(queueKey, batchSize);
        if (released == null || released.isEmpty()) {
            return 0;
        }

        int count = 0;
        for (TypedTuple<Object> item : released) {
            if (item.getValue() == null) {
                continue;
            }
            String userIdStr = item.getValue().toString();
            String tokenKey = PASS_TOKEN_PREFIX + eventId + ":" + userIdStr;
            String token = UUID.randomUUID().toString();
            redisTemplate.opsForValue().setIfAbsent(tokenKey, token, 15, TimeUnit.MINUTES);
            count++;
        }

        if (count > 0) {
            log.info("🚦 [Waiting Room] Đã xả van cấp passToken cho {} user đầu hàng đợi sự kiện [{}]", count, eventId);
        }
        return count;
    }

    // 5. Kiểm tra xem Token thông hành có hợp lệ không
    public boolean validatePassToken(Long eventId, Long userId, String token) {
        if (token == null || token.isBlank()) {
            return false;
        }
        String tokenKey = PASS_TOKEN_PREFIX + eventId + ":" + userId;
        Object storedToken = redisTemplate.opsForValue().get(tokenKey);
        return storedToken != null && storedToken.equals(token);
    }

    // 6. Hủy (consume) passToken sau khi giữ chỗ thành công để chống dùng lại nhiều lần
    public void consumePassToken(Long eventId, Long userId) {
        String tokenKey = PASS_TOKEN_PREFIX + eventId + ":" + userId;
        redisTemplate.delete(tokenKey);
    }
}
