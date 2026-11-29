package com.eventix.modules.ticket.service;

import com.eventix.config.rabbitmq.RabbitMQConfig;
import com.eventix.modules.event.entity.Zone;
import com.eventix.modules.event.entity.ZoneType;
import com.eventix.modules.event.repository.ZoneRepository;
import com.eventix.modules.payment.dto.TicketIssuanceEvent;
import com.eventix.modules.ticket.entity.Ticket;
import com.eventix.modules.ticket.entity.TicketStatus;
import com.eventix.modules.ticket.repository.TicketRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Service
@RequiredArgsConstructor
@Slf4j
public class TicketConsumer {

    private final TicketRepository ticketRepository;
    private final ZoneRepository zoneRepository;
    private final RedisTemplate<String, Object> redisTemplate;
    private final RedissonClient redissonClient;
    private final SeatAllocationService seatAllocationService;

    private static final String IDEMPOTENCY_KEY_PREFIX = "idempotency:ticket:order:";

    /**
     * IDEMPOTENT CONSUMER PATTERN:
     * Đảm bảo tính nguyên vẹn ngay cả khi RabbitMQ gửi lại message (At-least-once delivery)
     * hoặc người dùng bị trigger thanh toán trùng lặp.
     */
    @RabbitListener(queues = RabbitMQConfig.TICKET_ISSUANCE_QUEUE)
    @Transactional
    public void handleTicketIssuance(TicketIssuanceEvent event) {
        Long orderId = event.getOrderId();
        log.info("📥 [RabbitMQ Consumer] Nhận yêu cầu xuất {} vé cho Order [{}]", event.getQuantity(), orderId);

        // KHÓA PHÂN TÁN CHỐNG MULTI-THREAD TRÊN CÙNG MỘT ORDER KHI XUẤT VÉ
        String lockKey = "lock:issuance:order:" + orderId;
        RLock lock = redissonClient.getLock(lockKey);

        try {
            boolean isLocked = lock.tryLock(5, 15, TimeUnit.SECONDS);
            if (!isLocked) {
                log.warn("⚠️ Order [{}] đang được một Consumer khác xử lý xuất vé, bỏ qua để tránh trùng lặp.", orderId);
                return;
            }

            // LỚP KIỂM TRA 1: Redis Idempotency Key (Kiểm tra nhanh trên RAM)
            String idempotencyKey = IDEMPOTENCY_KEY_PREFIX + orderId;
            Boolean isFirstProcessing = redisTemplate.opsForValue().setIfAbsent(idempotencyKey, "PROCESSING", Duration.ofHours(24));
            if (Boolean.FALSE.equals(isFirstProcessing)) {
                log.warn("🛡️ [Idempotency Hit] Order [{}] đã được xử lý hoặc đang xử lý xuất vé trước đó. Bỏ qua message trùng lặp!", orderId);
                return;
            }

            // LỚP KIỂM TRA 2: Database Check (Chốt chặn kiên cố nếu Redis bị restart)
            if (ticketRepository.existsByOrderId(orderId)) {
                log.warn("🛡️ [Database Idempotency Hit] Vé của Order [{}] đã tồn tại trong cơ sở dữ liệu. Bỏ qua xuất vé!", orderId);
                return;
            }

            // KIỂM TRA ZONE & PHÂN BỔ GHẾ NGUYÊN TỬ CHO SEATED ZONE
            Zone zone = zoneRepository.findById(event.getZoneId()).orElse(null);
            List<String> allocatedSeats = null;

            if (zone != null && zone.getZoneType() == ZoneType.SEATED) {
                allocatedSeats = seatAllocationService.allocateSeats(event.getZoneId(), event.getQuantity());
                if (allocatedSeats == null || allocatedSeats.size() < event.getQuantity()) {
                    log.error("❌ Hết ghế hoặc không thể phân bổ {} ghế SEATED cho Zone [{}] - Order [{}]",
                            event.getQuantity(), event.getZoneId(), orderId);
                    throw new IllegalStateException("Không đủ ghế khả dụng cho SEATED Zone: " + event.getZoneId());
                }
                log.info("🪑 Đã phân bổ ghế thành công bằng Redis Lua Script cho Order [{}]: {}", orderId, allocatedSeats);
            }

            try {
                // TIẾN HÀNH XUẤT VÉ
                for (int i = 0; i < event.getQuantity(); i++) {
                    String ticketCode = "TKT-" + event.getEventId() + "-"
                            + UUID.randomUUID().toString().substring(0, 8).toUpperCase();

                    String seatNumber = (allocatedSeats != null && i < allocatedSeats.size())
                            ? allocatedSeats.get(i)
                            : null;

                    Ticket ticket = Ticket.builder()
                            .ticketCode(ticketCode)
                            .orderId(event.getOrderId())
                            .userId(event.getUserId())
                            .zoneId(event.getZoneId())
                            .status(TicketStatus.ISSUED)
                            .seatNumber(seatNumber)
                            .build();

                    ticketRepository.save(ticket);
                }

                // ĐỒNG BỘ TRỪ KHO VÉ THỰC TẾ TRONG POSTGRESQL (Sync Persistence DB)
                int updatedRows = zoneRepository.decrementAvailableCapacity(event.getZoneId(), event.getQuantity());
                if (updatedRows > 0) {
                    log.info("📊 Đã đồng bộ trừ {} vé trong Database (bảng zones) cho Zone [{}]", event.getQuantity(), event.getZoneId());
                } else {
                    log.warn("⚠️ Cảnh báo: Không thể trừ availableCapacity trong DB cho Zone [{}] (Có thể đã hết vé)", event.getZoneId());
                }

                // Đánh dấu hoàn thành trên Redis
                redisTemplate.opsForValue().set(idempotencyKey, "COMPLETED", Duration.ofHours(24));

                log.info("✅ XUẤT VÉ THÀNH CÔNG: Đã tạo xong {} vé cho đơn hàng [{}]. Chống trùng lặp tuyệt đối.", event.getQuantity(), orderId);
            } catch (Exception ex) {
                // Nếu quá trình lưu vé DB hoặc trừ kho bị lỗi, rollback lại ghế vào Redis List
                if (allocatedSeats != null && !allocatedSeats.isEmpty()) {
                    seatAllocationService.rollbackSeats(event.getZoneId(), allocatedSeats);
                }
                throw ex;
            }

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.error("Lỗi ngắt luồng khi xử lý xuất vé cho Order [{}]", orderId, e);
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }
}