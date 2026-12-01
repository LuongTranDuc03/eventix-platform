package com.eventix.modules.ticket.service;

import com.eventix.modules.ticket.entity.TicketTransfer;
import com.eventix.modules.ticket.entity.TransferStatus;
import com.eventix.modules.ticket.repository.TicketTransferRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;

/**
 * Quét định kỳ mỗi 60 giây các yêu cầu chuyển vé PENDING đã quá hạn (24h)
 * để hoàn trả vé về trạng thái ISSUED cho người gửi.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class TransferExpirationScheduler {

    private final TicketTransferRepository ticketTransferRepository;
    private final TicketTransferService ticketTransferService;

    @Scheduled(fixedDelay = 60000)
    public void expirePendingTransfers() {
        List<TicketTransfer> expiredTransfers = ticketTransferRepository
                .findByStatusAndExpiresAtBefore(TransferStatus.PENDING, Instant.now());

        if (expiredTransfers.isEmpty()) {
            return;
        }

        log.info("⏰ [Transfer Expiration Scheduler] Phát hiện {} yêu cầu chuyển vé đã quá hạn", expiredTransfers.size());
        for (TicketTransfer transfer : expiredTransfers) {
            try {
                ticketTransferService.expireTransfer(transfer.getId(), transfer.getTicketId());
            } catch (Exception ex) {
                log.error("❌ Lỗi khi xử lý hết hạn cho transfer [{}]", transfer.getId(), ex);
            }
        }
    }
}

