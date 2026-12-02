package com.eventix.modules.payment.service;

import com.eventix.common.exception.AppException;
import com.eventix.common.exception.ErrorCode;
import com.eventix.config.rabbitmq.RabbitMQConfig;
import com.eventix.modules.order.entity.Order;
import com.eventix.modules.order.entity.OrderStatus;
import com.eventix.modules.order.repository.OrderRepository;
import com.eventix.modules.payment.dto.TicketIssuanceEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.concurrent.TimeUnit;

@Service
@RequiredArgsConstructor
@Slf4j
public class PaymentService {

    private final OrderRepository orderRepository;
    private final RedisTemplate<String, Object> redisTemplate;
    private final RabbitTemplate rabbitTemplate;
    private final RedissonClient redissonClient;

    @Transactional
    public void simulatePaymentSuccess(Long userId, Long orderId) {
        String lockKey = "lock:order:" + orderId;
        RLock lock = redissonClient.getLock(lockKey);

        try {
            // Xin khóa phân tán Redisson trên orderId để chống Race Condition với Worker tự
            // động hủy / hết hạn
            boolean isLocked = lock.tryLock(5, 10, TimeUnit.SECONDS);
            if (!isLocked) {
                throw new AppException(ErrorCode.OPTIMISTIC_LOCK_CONFLICT,
                        "Đơn hàng đang được hệ thống xử lý, vui lòng không thao tác lại");
            }

            Order order = orderRepository.findById(orderId)
                    .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy đơn hàng"));
            if (!order.getUserId().equals(userId)) {
                throw new AppException(ErrorCode.FORBIDDEN, "Bạn không có quyền thanh toán đơn hàng này");
            }

            if (order.getStatus() != OrderStatus.PENDING) {
                throw new AppException(ErrorCode.INVALID_REQUEST,
                        "Đơn hàng không ở trạng thái chờ thanh toán hoặc đã bị hủy/thanh toán trước đó");
            }

            if (Instant.now().isAfter(order.getExpiresAt())) {
                order.setStatus(OrderStatus.EXPIRED);
                orderRepository.save(order);
                throw new AppException(ErrorCode.ORDER_EXPIRED, "Đơn hàng đã quá hạn 10 phút và không thể thanh toán");
            }

            // 1. Cập nhật trạng thái đơn thành PAID
            order.setStatus(OrderStatus.PAID);
            orderRepository.save(order);

            // 2. Xóa key giữ chỗ trên Redis (vì đã thanh toán thành công, không sợ timeout
            // nữa)
            String orderHoldKey = "order:hold:" + orderId;
            redisTemplate.delete(orderHoldKey);

            // 3. Đẩy thông điệp sang RabbitMQ để tiến trình ngầm sinh vé bất đồng bộ
            TicketIssuanceEvent event = TicketIssuanceEvent.builder()
                    .orderId(order.getId())
                    .userId(order.getUserId())
                    .eventId(order.getEventId())
                    .zoneId(order.getZoneId())
                    .quantity(order.getQuantity())
                    .build();

            rabbitTemplate.convertAndSend(
                    RabbitMQConfig.TICKET_EXCHANGE,
                    RabbitMQConfig.TICKET_ROUTING_KEY,
                    event);

            log.info("💳 THANH TOÁN THÀNH CÔNG CHO ĐƠN HÀNG [{}]: Đã đẩy sự kiện sang RabbitMQ", orderId);

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AppException(ErrorCode.INTERNAL_SERVER_ERROR, "Lỗi luồng xử lý khóa đơn hàng khi thanh toán");
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }
}