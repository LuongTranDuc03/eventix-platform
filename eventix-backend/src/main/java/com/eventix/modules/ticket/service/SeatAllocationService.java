package com.eventix.modules.ticket.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@Service
@RequiredArgsConstructor
@Slf4j
public class SeatAllocationService {

    private final StringRedisTemplate stringRedisTemplate;

    private static final String SEATS_KEY_PREFIX = "zone:%d:seats";

    /**
     * Lua Script nguyên tử để bốc N ghế liên tiếp từ Redis List.
     * Đảm bảo:
     * 1. Kiểm tra đủ số lượng ghế còn lại không (LLEN >= count).
     * 2. Bốc tuần tự đúng N ghế liên tiếp qua LPOP mà không bị bất kỳ thread/consumer nào khác xen ngang.
     * 3. Trả về danh sách ghế hoặc nil (nếu không đủ ghế).
     */
    private static final String ALLOCATE_SEATS_LUA = """
            local key = KEYS[1]
            local count = tonumber(ARGV[1])
            local available = redis.call('LLEN', key)
            if available < count then
                return nil
            end
            local seats = {}
            for i = 1, count do
                table.insert(seats, redis.call('LPOP', key))
            end
            return seats
            """;

    /**
     * Bốc nguyên tử N ghế cho Zone SEATED từ Redis List.
     *
     * @param zoneId   ID của zone
     * @param quantity Số lượng ghế cần bốc
     * @return Danh sách số ghế (ví dụ: ["A-01", "A-02"]) hoặc null nếu không đủ ghế
     */
    public List<String> allocateSeats(Long zoneId, int quantity) {
        if (quantity <= 0) {
            return Collections.emptyList();
        }

        String key = String.format(SEATS_KEY_PREFIX, zoneId);

        DefaultRedisScript<List> redisScript = new DefaultRedisScript<>();
        redisScript.setScriptText(ALLOCATE_SEATS_LUA);
        redisScript.setResultType(List.class);

        @SuppressWarnings("unchecked")
        List<String> seats = stringRedisTemplate.execute(
                redisScript,
                Collections.singletonList(key),
                String.valueOf(quantity)
        );

        return seats;
    }

    /**
     * Hoàn trả ghế về đầu Redis List trong trường hợp đơn hàng hoặc việc lưu DB bị lỗi (Compensating rollback).
     *
     * @param zoneId ID của zone
     * @param seats  Danh sách ghế cần hoàn trả
     */
    public void rollbackSeats(Long zoneId, List<String> seats) {
        if (seats == null || seats.isEmpty()) {
            return;
        }

        String key = String.format(SEATS_KEY_PREFIX, zoneId);
        // Hoàn trả theo thứ tự ngược lại bằng LPUSH để bảo toàn thứ tự ghế ban đầu
        for (int i = seats.size() - 1; i >= 0; i--) {
            stringRedisTemplate.opsForList().leftPush(key, seats.get(i));
        }

        log.info("🔄 [Rollback Seats] Đã hoàn trả lại {} ghế vào Redis cho Zone [{}]: {}",
                seats.size(), zoneId, seats);
    }

    /**
     * Nạp (hoặc nạp lại) danh sách ghế động theo cấu hình (ví dụ Admin cấu hình hàng A: 100 ghế, B: 200 ghế...).
     *
     * @param zoneId ID của zone
     * @param seats  Danh sách ghế đã được format (A-01, A-02, ...)
     */
    public void initSeats(Long zoneId, List<String> seats) {
        if (seats == null || seats.isEmpty()) {
            return;
        }

        String key = String.format(SEATS_KEY_PREFIX, zoneId);
        stringRedisTemplate.delete(key);
        stringRedisTemplate.opsForList().rightPushAll(key, seats);

        log.info("🎯 [Init Seats] Đã nạp {} ghế vào Redis cho Zone [{}]", seats.size(), zoneId);
    }
}
