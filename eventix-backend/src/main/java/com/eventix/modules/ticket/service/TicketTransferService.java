package com.eventix.modules.ticket.service;

import com.eventix.common.exception.AppException;
import com.eventix.common.exception.ErrorCode;
import com.eventix.common.ratelimit.RateLimiterService;
import com.eventix.common.util.MaskingUtils;
import com.eventix.modules.auth.entity.User;
import com.eventix.modules.auth.repository.UserRepository;
import com.eventix.modules.auth.service.UserService;
import com.eventix.modules.event.entity.Event;
import com.eventix.modules.event.entity.EventStatus;
import com.eventix.modules.event.entity.Zone;
import com.eventix.modules.event.repository.ZoneRepository;
import com.eventix.modules.notification.entity.NotificationType;
import com.eventix.modules.notification.service.NotificationService;
import com.eventix.modules.ticket.dto.TicketTransferResponse;
import com.eventix.modules.ticket.dto.TransferTicketRequest;
import com.eventix.modules.ticket.entity.Ticket;
import com.eventix.modules.ticket.entity.TicketStatus;
import com.eventix.modules.ticket.entity.TicketTransfer;
import com.eventix.modules.ticket.entity.TransferStatus;
import com.eventix.modules.ticket.repository.TicketRepository;
import com.eventix.modules.ticket.repository.TicketTransferRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class TicketTransferService {

    private final TicketRepository ticketRepository;
    private final TicketTransferRepository ticketTransferRepository;
    private final ZoneRepository zoneRepository;
    private final UserRepository userRepository;
    private final UserService userService;
    private final NotificationService notificationService;
    private final RateLimiterService rateLimiterService;
    private final RedissonClient redissonClient;
    private final TransactionTemplate transactionTemplate;

    private static final String TRANSFER_LOCK_PREFIX = "lock:ticket:transfer:";
    private static final int TRANSFER_MAX_REQUESTS_PER_MINUTE = 10;
    private static final long TRANSFER_EXPIRATION_HOURS = 24L;

    /**
     * Bước 2: Chủ vé (User A) tạo yêu cầu chuyển vé sang tài khoản đã đăng ký (User B).
     * Khóa vé sang TRANSFERRING, tạo record PENDING và gửi thông báo cho User B.
     */
    public TicketTransferResponse initiateTransfer(Long currentUserId, Long ticketId, TransferTicketRequest request) {
        rateLimiterService.checkLimit("transfer_create:" + currentUserId,
                TRANSFER_MAX_REQUESTS_PER_MINUTE, Duration.ofMinutes(1));

        return executeWithTicketLock(ticketId, () -> transactionTemplate.execute(status -> {
            Ticket ticket = ticketRepository.findById(ticketId)
                    .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy vé"));

            if (!ticket.getUserId().equals(currentUserId)) {
                throw new AppException(ErrorCode.FORBIDDEN, "Bạn không phải chủ sở hữu của vé này");
            }

            validateTicketTransferable(ticket);

            if (ticketTransferRepository.existsByTicketIdAndStatus(ticketId, TransferStatus.PENDING)) {
                throw new AppException(ErrorCode.TICKET_ALREADY_TRANSFERRING);
            }

            Zone zone = zoneRepository.findById(ticket.getZoneId())
                    .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy phân khu của vé"));
            Event event = zone.getEvent();
            if (event.getStatus() == EventStatus.CANCELLED) {
                throw new AppException(ErrorCode.TICKET_NOT_TRANSFERABLE,
                        "Sự kiện đã bị hủy, không thể chuyển nhượng vé");
            }

            User sender = userRepository.findById(currentUserId)
                    .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy thông tin người gửi"));

            User recipient = userService.resolveRecipientForTransfer(
                    currentUserId, request.getRecipientUserId(), request.getIdentifier());

            validateRecipientTicketLimit(recipient.getId(), event, null);

            ticket.setStatus(TicketStatus.TRANSFERRING);
            ticketRepository.save(ticket);

            TicketTransfer transfer = TicketTransfer.builder()
                    .ticketId(ticket.getId())
                    .fromUserId(currentUserId)
                    .toUserId(recipient.getId())
                    .status(TransferStatus.PENDING)
                    .oldTicketCode(ticket.getTicketCode())
                    .note(request.getNote() != null ? request.getNote().trim() : null)
                    .expiresAt(Instant.now().plus(TRANSFER_EXPIRATION_HOURS, ChronoUnit.HOURS))
                    .build();

            TicketTransfer savedTransfer = ticketTransferRepository.save(transfer);

            notificationService.sendNotification(
                    recipient.getId(),
                    recipient.getEmail(),
                    NotificationType.TICKET_TRANSFER_RECEIVED,
                    "Bạn nhận được lời mời chuyển vé",
                    String.format("Bạn nhận được 1 vé (%s - %s) từ %s, vào mục 'Vé chờ nhận' để xác nhận.",
                            event.getTitle(), zone.getName(), sender.getFullName()),
                    savedTransfer.getId());

            log.info("🎟️ [Ticket Transfer] User [{}] đã gửi yêu cầu chuyển vé [{}] cho User [{}]",
                    currentUserId, ticketId, recipient.getId());

            return buildSingleResponse(savedTransfer, ticket, zone, event, sender, recipient, currentUserId);
        }));
    }

    /**
     * Bước 3a: User B xem danh sách lời mời nhận vé.
     */
    @Transactional(readOnly = true)
    public List<TicketTransferResponse> getIncomingTransfers(Long currentUserId, TransferStatus status) {
        List<TicketTransfer> transfers = (status != null)
                ? ticketTransferRepository.findByToUserIdAndStatusOrderByCreatedAtDesc(currentUserId, status)
                : ticketTransferRepository.findByToUserIdOrderByCreatedAtDesc(currentUserId);
        return enrichTransfers(transfers, currentUserId);
    }

    /**
     * Xem danh sách yêu cầu chuyển vé đã gửi đi (User A).
     */
    @Transactional(readOnly = true)
    public List<TicketTransferResponse> getOutgoingTransfers(Long currentUserId, TransferStatus status) {
        List<TicketTransfer> transfers = (status != null)
                ? ticketTransferRepository.findByFromUserIdAndStatusOrderByCreatedAtDesc(currentUserId, status)
                : ticketTransferRepository.findByFromUserIdOrderByCreatedAtDesc(currentUserId);
        return enrichTransfers(transfers, currentUserId);
    }

    /**
     * Bước 3b: User B chấp nhận nhận vé -> chuyển quyền sở hữu, mở lại trạng thái ISSUED và sinh ticket_code (QR) mới.
     */
    public TicketTransferResponse acceptTransfer(Long currentUserId, Long transferId) {
        TicketTransfer initial = ticketTransferRepository.findById(transferId)
                .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy yêu cầu chuyển vé"));

        final boolean[] expiredFlag = { false };

        TicketTransferResponse response = executeWithTicketLock(initial.getTicketId(), () ->
                transactionTemplate.execute(status -> {
                    TicketTransfer transfer = ticketTransferRepository.findById(transferId)
                            .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy yêu cầu chuyển vé"));

                    if (!transfer.getToUserId().equals(currentUserId)) {
                        throw new AppException(ErrorCode.FORBIDDEN, "Bạn không phải người nhận của yêu cầu chuyển vé này");
                    }

                    if (transfer.getStatus() != TransferStatus.PENDING) {
                        throw new AppException(ErrorCode.TRANSFER_ALREADY_PROCESSED);
                    }

                    Ticket ticket = ticketRepository.findById(transfer.getTicketId())
                            .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy vé"));

                    if (Instant.now().isAfter(transfer.getExpiresAt())) {
                        markTransferExpired(transfer, ticket);
                        expiredFlag[0] = true;
                        return null;
                    }

                    if (ticket.getStatus() != TicketStatus.TRANSFERRING
                            || !ticket.getUserId().equals(transfer.getFromUserId())) {
                        throw new AppException(ErrorCode.TICKET_NOT_TRANSFERABLE,
                                "Trạng thái vé không hợp lệ để hoàn tất chuyển nhượng");
                    }

                    User recipient = userRepository.findById(currentUserId)
                            .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy tài khoản người nhận"));
                    if (!Boolean.TRUE.equals(recipient.getIsActive())) {
                        throw new AppException(ErrorCode.RECIPIENT_INACTIVE);
                    }

                    User sender = userRepository.findById(transfer.getFromUserId())
                            .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy thông tin người gửi"));

                    Zone zone = zoneRepository.findById(ticket.getZoneId())
                            .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy phân khu của vé"));
                    Event event = zone.getEvent();
                    if (event.getStatus() == EventStatus.CANCELLED) {
                        throw new AppException(ErrorCode.TICKET_NOT_TRANSFERABLE,
                                "Sự kiện đã bị hủy, không thể nhận chuyển nhượng vé");
                    }

                    validateRecipientTicketLimit(recipient.getId(), event, transfer.getId());

                    // Sinh mã vé/QR mới để vô hiệu hóa hoàn toàn mã QR cũ của User A
                    String newTicketCode = generateUniqueTicketCode(event.getId());

                    ticket.setUserId(recipient.getId());
                    ticket.setStatus(TicketStatus.ISSUED);
                    ticket.setTicketCode(newTicketCode);
                    ticketRepository.save(ticket);

                    transfer.setStatus(TransferStatus.ACCEPTED);
                    transfer.setNewTicketCode(newTicketCode);
                    transfer.setRespondedAt(Instant.now());
                    TicketTransfer savedTransfer = ticketTransferRepository.save(transfer);

                    notificationService.sendNotification(
                            sender.getId(),
                            sender.getEmail(),
                            NotificationType.TICKET_TRANSFER_ACCEPTED,
                            "Chuyển vé thành công",
                            String.format("%s đã chấp nhận nhận vé (%s - %s) từ bạn.",
                                    recipient.getFullName(), event.getTitle(), zone.getName()),
                            savedTransfer.getId());

                    log.info("✅ [Ticket Transfer] Transfer [{}] đã được User [{}] chấp nhận. Chủ vé mới: [{}], QR mới: [{}]",
                            transferId, currentUserId, recipient.getId(), newTicketCode);

                    return buildSingleResponse(savedTransfer, ticket, zone, event, sender, recipient, currentUserId);
                }));

        if (expiredFlag[0]) {
            throw new AppException(ErrorCode.TRANSFER_EXPIRED);
        }
        return response;
    }

    /**
     * Bước 3c: User B từ chối nhận vé -> trả vé về trạng thái ISSUED cho User A.
     */
    public TicketTransferResponse rejectTransfer(Long currentUserId, Long transferId) {
        return respondReturnToSender(currentUserId, transferId, false);
    }

    /**
     * User A chủ động thu hồi yêu cầu chuyển vé khi User B chưa phản hồi.
     */
    public TicketTransferResponse cancelTransfer(Long currentUserId, Long transferId) {
        return respondReturnToSender(currentUserId, transferId, true);
    }

    private TicketTransferResponse respondReturnToSender(Long currentUserId, Long transferId, boolean isCancelBySender) {
        TicketTransfer initial = ticketTransferRepository.findById(transferId)
                .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy yêu cầu chuyển vé"));

        return executeWithTicketLock(initial.getTicketId(), () -> transactionTemplate.execute(status -> {
            TicketTransfer transfer = ticketTransferRepository.findById(transferId)
                    .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy yêu cầu chuyển vé"));

            Long expectedActor = isCancelBySender ? transfer.getFromUserId() : transfer.getToUserId();
            if (!expectedActor.equals(currentUserId)) {
                throw new AppException(ErrorCode.FORBIDDEN,
                        isCancelBySender
                                ? "Bạn không có quyền hủy yêu cầu chuyển vé này"
                                : "Bạn không phải người nhận của yêu cầu chuyển vé này");
            }

            if (transfer.getStatus() != TransferStatus.PENDING) {
                throw new AppException(ErrorCode.TRANSFER_ALREADY_PROCESSED);
            }

            Ticket ticket = ticketRepository.findById(transfer.getTicketId())
                    .orElseThrow(() -> new AppException(ErrorCode.NOT_FOUND, "Không tìm thấy vé"));

            if (ticket.getStatus() == TicketStatus.TRANSFERRING) {
                ticket.setStatus(TicketStatus.ISSUED);
                ticketRepository.save(ticket);
            }

            transfer.setStatus(isCancelBySender ? TransferStatus.CANCELLED : TransferStatus.REJECTED);
            transfer.setRespondedAt(Instant.now());
            TicketTransfer savedTransfer = ticketTransferRepository.save(transfer);

            User sender = userRepository.findById(transfer.getFromUserId()).orElse(null);
            User recipient = userRepository.findById(transfer.getToUserId()).orElse(null);
            Zone zone = zoneRepository.findById(ticket.getZoneId()).orElse(null);
            Event event = zone != null ? zone.getEvent() : null;

            String eventTitle = event != null ? event.getTitle() : "Sự kiện";
            if (isCancelBySender && recipient != null) {
                notificationService.sendNotification(
                        recipient.getId(),
                        recipient.getEmail(),
                        NotificationType.TICKET_TRANSFER_CANCELLED,
                        "Lời mời chuyển vé đã bị hủy",
                        String.format("%s đã hủy lời mời chuyển vé (%s).",
                                sender != null ? sender.getFullName() : "Người gửi", eventTitle),
                        savedTransfer.getId());
            } else if (!isCancelBySender && sender != null) {
                notificationService.sendNotification(
                        sender.getId(),
                        sender.getEmail(),
                        NotificationType.TICKET_TRANSFER_REJECTED,
                        "Yêu cầu chuyển vé bị từ chối",
                        String.format("%s đã từ chối nhận vé (%s). Vé đã được hoàn về ví của bạn.",
                                recipient != null ? recipient.getFullName() : "Người nhận", eventTitle),
                        savedTransfer.getId());
            }

            log.info("↩️ [Ticket Transfer] Transfer [{}] đã chuyển sang trạng thái [{}] bởi User [{}]",
                    transferId, savedTransfer.getStatus(), currentUserId);

            return buildSingleResponse(savedTransfer, ticket, zone, event, sender, recipient, currentUserId);
        }));
    }

    /**
     * Đánh dấu yêu cầu chuyển vé hết hạn và khôi phục vé về ISSUED cho người gửi.
     */
    public void expireTransfer(Long transferId, Long ticketId) {
        executeWithTicketLock(ticketId, () -> transactionTemplate.execute(status -> {
            TicketTransfer transfer = ticketTransferRepository.findById(transferId).orElse(null);
            if (transfer == null || transfer.getStatus() != TransferStatus.PENDING) {
                return null;
            }
            Ticket ticket = ticketRepository.findById(transfer.getTicketId()).orElse(null);
            if (ticket != null) {
                markTransferExpired(transfer, ticket);
            }
            return null;
        }));
    }

    private void markTransferExpired(TicketTransfer transfer, Ticket ticket) {
        if (ticket.getStatus() == TicketStatus.TRANSFERRING) {
            ticket.setStatus(TicketStatus.ISSUED);
            ticketRepository.save(ticket);
        }
        transfer.setStatus(TransferStatus.EXPIRED);
        transfer.setRespondedAt(Instant.now());
        ticketTransferRepository.save(transfer);

        userRepository.findById(transfer.getFromUserId()).ifPresent(sender ->
                notificationService.sendNotification(
                        sender.getId(),
                        sender.getEmail(),
                        NotificationType.TICKET_TRANSFER_EXPIRED,
                        "Lời mời chuyển vé đã hết hạn",
                        "Yêu cầu chuyển vé của bạn đã quá hạn xác nhận. Vé đã được hoàn về trạng thái hợp lệ trong ví của bạn.",
                        transfer.getId()));
    }

    private void validateTicketTransferable(Ticket ticket) {
        if (ticket.getStatus() == TicketStatus.TRANSFERRING) {
            throw new AppException(ErrorCode.TICKET_ALREADY_TRANSFERRING);
        }
        if (ticket.getStatus() == TicketStatus.CHECKED_IN) {
            throw new AppException(ErrorCode.TICKET_NOT_TRANSFERABLE, "Vé đã được check-in tại cổng nên không thể chuyển nhượng");
        }
        if (ticket.getStatus() == TicketStatus.REVOKED) {
            throw new AppException(ErrorCode.TICKET_NOT_TRANSFERABLE, "Vé đã bị thu hồi nên không thể chuyển nhượng");
        }
        if (ticket.getStatus() != TicketStatus.ISSUED) {
            throw new AppException(ErrorCode.TICKET_NOT_TRANSFERABLE);
        }
    }

    private void validateRecipientTicketLimit(Long recipientId, Event event, Long excludeTransferId) {
        Integer maxTickets = event.getMaxTicketsPerUser();
        if (maxTickets == null || maxTickets <= 0) {
            return;
        }
        long currentTickets = ticketRepository.countActiveTicketsByUserAndEvent(recipientId, event.getId());
        long pendingIncoming = (excludeTransferId == null)
                ? ticketTransferRepository.countPendingIncomingByUserAndEvent(recipientId, event.getId())
                : ticketTransferRepository.countOtherPendingIncomingByUserAndEvent(
                        recipientId, event.getId(), excludeTransferId);

        if (currentTickets + pendingIncoming >= maxTickets) {
            throw new AppException(ErrorCode.TICKET_LIMIT_EXCEEDED,
                    String.format("Người nhận đã đạt giới hạn tối đa %d vé cho sự kiện này", maxTickets));
        }
    }

    private String generateUniqueTicketCode(Long eventId) {
        String candidate;
        do {
            candidate = "TKT-" + eventId + "-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        } while (ticketRepository.existsByTicketCode(candidate));
        return candidate;
    }

    private <T> T executeWithTicketLock(Long ticketId, Supplier<T> action) {
        String lockKey = TRANSFER_LOCK_PREFIX + ticketId;
        RLock lock = redissonClient.getLock(lockKey);
        try {
            boolean isLocked = lock.tryLock(3, 10, TimeUnit.SECONDS);
            if (!isLocked) {
                throw new AppException(ErrorCode.OPTIMISTIC_LOCK_CONFLICT,
                        "Vé này đang được xử lý trong một giao dịch khác, vui lòng thử lại");
            }
            try {
                return action.get();
            } finally {
                if (lock.isHeldByCurrentThread()) {
                    lock.unlock();
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AppException(ErrorCode.INTERNAL_SERVER_ERROR, "Lỗi gián đoạn khi khóa giao dịch chuyển vé");
        }
    }

    private List<TicketTransferResponse> enrichTransfers(List<TicketTransfer> transfers, Long viewerUserId) {
        if (transfers.isEmpty()) {
            return List.of();
        }

        Set<Long> ticketIds = transfers.stream().map(TicketTransfer::getTicketId).collect(Collectors.toSet());
        Map<Long, Ticket> ticketMap = ticketRepository.findAllById(ticketIds).stream()
                .collect(Collectors.toMap(Ticket::getId, t -> t));

        Set<Long> zoneIds = ticketMap.values().stream().map(Ticket::getZoneId).collect(Collectors.toSet());
        Map<Long, Zone> zoneMap = zoneRepository.findAllById(zoneIds).stream()
                .collect(Collectors.toMap(Zone::getId, z -> z));

        Set<Long> userIds = new HashSet<>();
        for (TicketTransfer t : transfers) {
            userIds.add(t.getFromUserId());
            userIds.add(t.getToUserId());
        }
        Map<Long, User> userMap = userRepository.findAllById(userIds).stream()
                .collect(Collectors.toMap(User::getId, u -> u));

        return transfers.stream().map(transfer -> {
            Ticket ticket = ticketMap.get(transfer.getTicketId());
            Zone zone = ticket != null ? zoneMap.get(ticket.getZoneId()) : null;
            Event event = zone != null ? zone.getEvent() : null;
            User sender = userMap.get(transfer.getFromUserId());
            User recipient = userMap.get(transfer.getToUserId());
            return buildSingleResponse(transfer, ticket, zone, event, sender, recipient, viewerUserId);
        }).toList();
    }

    private TicketTransferResponse buildSingleResponse(
            TicketTransfer transfer,
            Ticket ticket,
            Zone zone,
            Event event,
            User sender,
            User recipient,
            Long viewerUserId) {
        // Chỉ hiển thị ticketCode cho người đang nắm giữ vé tại thời điểm xem
        String visibleTicketCode = null;
        if (ticket != null && ticket.getUserId().equals(viewerUserId)) {
            visibleTicketCode = ticket.getTicketCode();
        }

        return TicketTransferResponse.builder()
                .id(transfer.getId())
                .ticketId(transfer.getTicketId())
                .ticketCode(visibleTicketCode)
                .seatNumber(ticket != null ? ticket.getSeatNumber() : null)
                .zoneId(zone != null ? zone.getId() : (ticket != null ? ticket.getZoneId() : null))
                .zoneName(zone != null ? zone.getName() : null)
                .zoneType(zone != null ? zone.getZoneType().name() : null)
                .eventId(event != null ? event.getId() : null)
                .eventTitle(event != null ? event.getTitle() : null)
                .eventVenue(event != null ? event.getVenue() : null)
                .eventStartDate(event != null ? event.getSalesStartTime() : null)
                .fromUserId(transfer.getFromUserId())
                .fromUserName(sender != null ? sender.getFullName() : null)
                .fromUserMaskedEmail(sender != null ? MaskingUtils.maskEmail(sender.getEmail()) : null)
                .toUserId(transfer.getToUserId())
                .toUserName(recipient != null ? recipient.getFullName() : null)
                .toUserMaskedEmail(recipient != null ? MaskingUtils.maskEmail(recipient.getEmail()) : null)
                .status(transfer.getStatus())
                .note(transfer.getNote())
                .expiresAt(transfer.getExpiresAt())
                .respondedAt(transfer.getRespondedAt())
                .createdAt(transfer.getCreatedAt())
                .build();
    }
}

