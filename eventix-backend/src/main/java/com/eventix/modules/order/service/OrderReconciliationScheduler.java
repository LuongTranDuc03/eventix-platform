package com.eventix.modules.order.service;

import com.eventix.modules.order.entity.Order;
import com.eventix.modules.order.entity.OrderStatus;
import com.eventix.modules.order.repository.OrderRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * SAFETY NET SCHEDULER:
 * Quét định kỳ mỗi 60 giây để thu hồi vé của các đơn hàng quá 10 phút chưa thanh toán.
 * Đây là lớp phòng thủ thứ 2 (Dual Recovery) bổ trợ cho RabbitMQ Delayed Message,
 * đảm bảo không bao giờ bị rớt hay mất vé kể cả khi RabbitMQ bị gián đoạn.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class OrderReconciliationScheduler {

    private final OrderRepository orderRepository;
    private final RedisTemplate<String, Object> redisTemplate;
    private final RedissonClient redissonClient;

    private static final String STOCK_KEY_PREFIX = "zone:stock:";

    @Scheduled(fixedDelay = 60000) // Chạy mỗi 60 giây
    public void scanAndReleaseExpiredOrders() {
        Instant now = Instant.now();
        List<Order> expiredOrders = orderRepository.findByStatusAndExpiresAtBefore(OrderStatus.PENDING, now);

        if (expiredOrders.isEmpty()) {
            return;
        }

        log.info("⏰ [Safety Net Scheduler] Phát hiện {} đơn hàng PENDING đã quá hạn, tiến hành xử lý thu hồi...", expiredOrders.size());

        for (Order order : expiredOrders) {
            String lockKey = "lock:order:" + order.getId();
            RLock lock = redissonClient.getLock(lockKey);

            try {
                boolean isLocked = lock.tryLock(2, 5, TimeUnit.SECONDS);
                if (!isLocked) {
                    continue; // Đang được thanh toán hoặc Consumer khác xử lý -> Bỏ qua
                }

                // Kiểm tra lại trạng thái sau khi đã lấy được Lock
                Order currentOrder = orderRepository.findById(order.getId()).orElse(null);
                if (currentOrder != null && currentOrder.getStatus() == OrderStatus.PENDING) {
                    currentOrder.setStatus(OrderStatus.EXPIRED);
                    orderRepository.save(currentOrder);

                    // Hoàn lại kho vé vào Redis
                    String stockKey = STOCK_KEY_PREFIX + currentOrder.getZoneId();
                    redisTemplate.opsForValue().increment(stockKey, currentOrder.getQuantity());

                    // Dọn dẹp key tracking
                    String orderHoldKey = "order:hold:" + currentOrder.getId();
                    redisTemplate.delete(orderHoldKey);

                    log.info("🛡️ [Safety Net Scheduler] Đã thu hồi {} vé của Order [{}] quá hạn (Zone [{}]). Kho Redis đã phục hồi.",
                            currentOrder.getQuantity(), currentOrder.getId(), currentOrder.getZoneId());
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                log.error("Lỗi ngắt luồng trong Safety Net Scheduler cho Order [{}]", order.getId(), e);
            } finally {
                if (lock.isHeldByCurrentThread()) {
                    lock.unlock();
                }
            }
        }
    }
}
