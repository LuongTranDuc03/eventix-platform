package com.eventix.modules.ticket.service;

import com.eventix.common.exception.AppException;
import com.eventix.common.exception.ErrorCode;
import com.eventix.modules.ticket.entity.Ticket;
import com.eventix.modules.ticket.entity.TicketStatus;
import com.eventix.modules.ticket.repository.TicketRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.concurrent.TimeUnit;

@Service
@RequiredArgsConstructor
@Slf4j
public class GateCheckinService {

    private final TicketRepository ticketRepository;
    private final RedissonClient redissonClient;

    private static final String CHECKIN_LOCK_PREFIX = "lock:checkin:ticket:";

    public String scanTicket(String ticketCode, Long staffId) {
        String lockKey = CHECKIN_LOCK_PREFIX + ticketCode;
        RLock lock = redissonClient.getLock(lockKey);

        try {
            // Chờ tối đa 2 giây để lấy lock, tự động nhả sau 5 giây nếu có sự cố
            boolean isLocked = lock.tryLock(2, 5, TimeUnit.SECONDS);
            if (!isLocked) {
                log.warn("⚠️ XUNG ĐỘT QUÉT VÉ: Vé [{}] đang được xử lý đồng thời ở cổng khác", ticketCode);
                throw new AppException(ErrorCode.OPTIMISTIC_LOCK_CONFLICT,
                        "Vé này đang được xử lý tại cổng khác, vui lòng kiểm tra lại");
            }

            try {
                // Thực hiện xử lý nghiệp vụ check-in trong transaction
                return processCheckin(ticketCode, staffId);
            } finally {
                if (lock.isHeldByCurrentThread()) {
                    lock.unlock();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AppException(ErrorCode.INTERNAL_SERVER_ERROR, "Lỗi gián đoạn trong quá trình xử lý check-in");
        }
    }

    @Transactional
    public String processCheckin(String ticketCode, Long staffId) {
        Ticket ticket = ticketRepository.findByTicketCode(ticketCode)
                .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "Mã vé không tồn tại hoặc không hợp lệ"));

        // Chốt chặn 1: Kiểm tra xem vé đã được sử dụng chưa (Chống quét trùng / Gian lận)
        if (ticket.getStatus() == TicketStatus.CHECKED_IN) {
            log.warn("⚠️ CẢNH BÁO GIAN LẬN: Vé [{}] đã được check-in lúc [{}] bởi nhân viên ID [{}]",
                    ticketCode, ticket.getCheckedInAt(), ticket.getCheckedInBy());
            throw new AppException(ErrorCode.FORBIDDEN,
                    "CẢNH BÁO: Vé này đã được sử dụng trước đó vào lúc " + ticket.getCheckedInAt());
        }

        if (ticket.getStatus() == TicketStatus.REVOKED) {
            throw new AppException(ErrorCode.FORBIDDEN, "Vé này đã bị thu hồi hoặc hủy bỏ");
        }

        if (ticket.getStatus() == TicketStatus.TRANSFERRING) {
            throw new AppException(ErrorCode.FORBIDDEN, "Vé này đang trong quá trình chuyển nhượng và tạm khóa check-in");
        }

        // Chốt chặn 2: Đổi trạng thái vé sang CHECKED_IN
        ticket.setStatus(TicketStatus.CHECKED_IN);
        ticket.setCheckedInAt(Instant.now());
        ticket.setCheckedInBy(staffId);
        ticketRepository.save(ticket);

        log.info("🎟️ CHECK-IN THÀNH CÔNG: Vé [{}] đã vào cổng thành công bởi Staff ID [{}]", ticketCode, staffId);
        return "CHECK-IN THÀNH CÔNG: Chào mừng khán giả vào cửa!";
    }
}

