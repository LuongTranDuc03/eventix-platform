package com.eventix.modules.auth.service;

import com.eventix.common.exception.AppException;
import com.eventix.common.exception.ErrorCode;
import com.eventix.common.ratelimit.RateLimiterService;
import com.eventix.common.util.MaskingUtils;
import com.eventix.modules.auth.dto.TransferLookupResponse;
import com.eventix.modules.auth.entity.User;
import com.eventix.modules.auth.repository.UserRepository;
import com.eventix.modules.order.entity.OrderStatus;
import com.eventix.modules.order.repository.OrderRepository;
import com.eventix.modules.ticket.repository.TicketRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.Optional;

@Service
@RequiredArgsConstructor
@Slf4j
public class UserService {

    private final UserRepository userRepository;
    private final TicketRepository ticketRepository;
    private final OrderRepository orderRepository;
    private final RateLimiterService rateLimiterService;

    private static final int LOOKUP_MAX_REQUESTS_PER_MINUTE = 10;

    /**
     * Bước 1: Kiểm tra và tra cứu thông tin người nhận vé trước khi xác nhận chuyển.
     * Chống User Enumeration bằng Rate Limit, yêu cầu đã từng mua/sở hữu vé và che bớt dữ liệu nhạy cảm.
     */
    @Transactional(readOnly = true)
    public TransferLookupResponse lookupTransferRecipient(Long currentUserId, String identifier) {
        rateLimiterService.checkLimit("transfer_lookup:" + currentUserId,
                LOOKUP_MAX_REQUESTS_PER_MINUTE, Duration.ofMinutes(1));

        boolean hasTicketOrPaidOrder = ticketRepository.existsByUserId(currentUserId)
                || orderRepository.existsByUserIdAndStatus(currentUserId, OrderStatus.PAID);
        if (!hasTicketOrPaidOrder) {
            throw new AppException(ErrorCode.FORBIDDEN,
                    "Chỉ tài khoản đã từng mua hoặc sở hữu vé mới có thể sử dụng tính năng chuyển vé");
        }

        if (identifier == null || identifier.isBlank()) {
            throw new AppException(ErrorCode.INVALID_REQUEST, "Vui lòng nhập email hoặc số điện thoại người nhận");
        }

        User recipient = findUserByIdentifier(identifier)
                .orElseThrow(() -> new AppException(ErrorCode.RECIPIENT_NOT_FOUND));

        validateRecipientForTransfer(currentUserId, recipient);

        return TransferLookupResponse.builder()
                .userId(recipient.getId())
                .displayName(recipient.getFullName())
                .maskedEmail(MaskingUtils.maskEmail(recipient.getEmail()))
                .maskedPhone(MaskingUtils.maskPhone(recipient.getPhoneNumber()))
                .build();
    }

    /**
     * Xác thực lại người nhận bên trong transaction khi thực hiện chuyển vé (chống sửa request).
     */
    public User resolveRecipientForTransfer(Long currentUserId, Long recipientUserId, String identifier) {
        User recipientById = null;
        if (recipientUserId != null) {
            recipientById = userRepository.findById(recipientUserId)
                    .orElseThrow(() -> new AppException(ErrorCode.RECIPIENT_NOT_FOUND));
        }

        User recipientByIdentifier = null;
        if (identifier != null && !identifier.isBlank()) {
            recipientByIdentifier = findUserByIdentifier(identifier)
                    .orElseThrow(() -> new AppException(ErrorCode.RECIPIENT_NOT_FOUND));
        }

        if (recipientById == null && recipientByIdentifier == null) {
            throw new AppException(ErrorCode.VALIDATION_FAILED,
                    "Vui lòng cung cấp recipientUserId hoặc identifier của người nhận");
        }

        if (recipientById != null && recipientByIdentifier != null
                && !recipientById.getId().equals(recipientByIdentifier.getId())) {
            throw new AppException(ErrorCode.INVALID_REQUEST,
                    "Thông tin người nhận không khớp với tài khoản đã tra cứu");
        }

        User recipient = recipientById != null ? recipientById : recipientByIdentifier;
        validateRecipientForTransfer(currentUserId, recipient);
        return recipient;
    }

    public void validateRecipientForTransfer(Long currentUserId, User recipient) {
        if (recipient.getId().equals(currentUserId)) {
            throw new AppException(ErrorCode.SELF_TRANSFER_NOT_ALLOWED);
        }
        if (!Boolean.TRUE.equals(recipient.getIsActive())) {
            throw new AppException(ErrorCode.RECIPIENT_INACTIVE);
        }
    }

    private Optional<User> findUserByIdentifier(String identifier) {
        String normalized = identifier.trim();
        if (normalized.contains("@")) {
            return userRepository.findByEmailIgnoreCase(normalized);
        }
        return userRepository.findFirstByPhoneNumber(normalized);
    }
}

