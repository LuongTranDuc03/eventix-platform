package com.eventix.modules.auth.service;

import com.eventix.common.exception.AppException;
import com.eventix.common.exception.ErrorCode;
import com.eventix.common.ratelimit.RateLimiterService;
import com.eventix.modules.auth.dto.TransferLookupResponse;
import com.eventix.modules.auth.entity.User;
import com.eventix.modules.auth.repository.UserRepository;
import com.eventix.modules.order.entity.OrderStatus;
import com.eventix.modules.order.repository.OrderRepository;
import com.eventix.modules.ticket.repository.TicketRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class UserServiceTest {

    @Mock
    private UserRepository userRepository;

    @Mock
    private TicketRepository ticketRepository;

    @Mock
    private OrderRepository orderRepository;

    @Mock
    private RateLimiterService rateLimiterService;

    @InjectMocks
    private UserService userService;

    @Test
    @DisplayName("Lookup thành công theo email trả về thông tin đã masking")
    void lookupTransferRecipient_ByEmail_Success() {
        User recipient = User.builder()
                .id(2L)
                .email("friend@gmail.com")
                .fullName("Nguyen Van B")
                .phoneNumber("0901234123")
                .isActive(true)
                .build();

        when(ticketRepository.existsByUserId(1L)).thenReturn(true);
        when(userRepository.findByEmailIgnoreCase("friend@gmail.com")).thenReturn(Optional.of(recipient));

        TransferLookupResponse result = userService.lookupTransferRecipient(1L, "  friend@gmail.com ");

        assertThat(result.getUserId()).isEqualTo(2L);
        assertThat(result.getDisplayName()).isEqualTo("Nguyen Van B");
        assertThat(result.getMaskedEmail()).isEqualTo("fri***@gmail.com");
        assertThat(result.getMaskedPhone()).isEqualTo("090***123");
        verify(rateLimiterService).checkLimit("transfer_lookup:1", 10, Duration.ofMinutes(1));
    }

    @Test
    @DisplayName("Lookup thất bại với 404 RECIPIENT_NOT_FOUND khi chưa đăng ký")
    void lookupTransferRecipient_NotFound_Throws404() {
        when(ticketRepository.existsByUserId(1L)).thenReturn(true);
        when(userRepository.findFirstByPhoneNumber("0999888777")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> userService.lookupTransferRecipient(1L, "0999888777"))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.RECIPIENT_NOT_FOUND);
    }

    @Test
    @DisplayName("Lookup tự chuyển cho chính mình -> 400 SELF_TRANSFER_NOT_ALLOWED")
    void lookupTransferRecipient_Self_Throws400() {
        User self = User.builder()
                .id(1L)
                .email("me@gmail.com")
                .fullName("Nguyen Van A")
                .isActive(true)
                .build();

        when(ticketRepository.existsByUserId(1L)).thenReturn(true);
        when(userRepository.findByEmailIgnoreCase("me@gmail.com")).thenReturn(Optional.of(self));

        assertThatThrownBy(() -> userService.lookupTransferRecipient(1L, "me@gmail.com"))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.SELF_TRANSFER_NOT_ALLOWED);
    }

    @Test
    @DisplayName("Lookup tài khoản bị khóa -> 400 RECIPIENT_INACTIVE")
    void lookupTransferRecipient_Inactive_Throws400() {
        User lockedUser = User.builder()
                .id(2L)
                .email("locked@gmail.com")
                .fullName("Locked User")
                .isActive(false)
                .build();

        when(ticketRepository.existsByUserId(1L)).thenReturn(true);
        when(userRepository.findByEmailIgnoreCase("locked@gmail.com")).thenReturn(Optional.of(lockedUser));

        assertThatThrownBy(() -> userService.lookupTransferRecipient(1L, "locked@gmail.com"))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.RECIPIENT_INACTIVE);
    }

    @Test
    @DisplayName("User chưa mua hoặc sở hữu vé nào -> 403 FORBIDDEN")
    void lookupTransferRecipient_NoTicketOrOrder_Throws403() {
        when(ticketRepository.existsByUserId(1L)).thenReturn(false);
        when(orderRepository.existsByUserIdAndStatus(1L, OrderStatus.PAID)).thenReturn(false);

        assertThatThrownBy(() -> userService.lookupTransferRecipient(1L, "friend@gmail.com"))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.FORBIDDEN);
    }
}

