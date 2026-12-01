package com.eventix.modules.ticket.service;

import com.eventix.common.exception.AppException;
import com.eventix.common.exception.ErrorCode;
import com.eventix.common.ratelimit.RateLimiterService;
import com.eventix.modules.auth.entity.User;
import com.eventix.modules.auth.repository.UserRepository;
import com.eventix.modules.auth.service.UserService;
import com.eventix.modules.event.entity.Event;
import com.eventix.modules.event.entity.EventStatus;
import com.eventix.modules.event.entity.Zone;
import com.eventix.modules.event.entity.ZoneType;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TicketTransferServiceTest {

    @Mock
    private TicketRepository ticketRepository;
    @Mock
    private TicketTransferRepository ticketTransferRepository;
    @Mock
    private ZoneRepository zoneRepository;
    @Mock
    private UserRepository userRepository;
    @Mock
    private UserService userService;
    @Mock
    private NotificationService notificationService;
    @Mock
    private RateLimiterService rateLimiterService;
    @Mock
    private RedissonClient redissonClient;
    @Mock
    private TransactionTemplate transactionTemplate;
    @Mock
    private RLock lock;

    @InjectMocks
    private TicketTransferService ticketTransferService;

    private User sender;
    private User recipient;
    private Event event;
    private Zone zone;
    private Ticket ticket;

    @BeforeEach
    void setUp() throws InterruptedException {
        lenient().when(redissonClient.getLock(anyString())).thenReturn(lock);
        lenient().when(lock.tryLock(anyLong(), anyLong(), eq(TimeUnit.SECONDS))).thenReturn(true);
        lenient().when(lock.isHeldByCurrentThread()).thenReturn(true);
        lenient().when(transactionTemplate.execute(any())).thenAnswer(invocation -> {
            TransactionCallback<?> callback = invocation.getArgument(0);
            return callback.doInTransaction(null);
        });

        sender = User.builder()
                .id(1L)
                .email("sender@gmail.com")
                .fullName("Nguyen Van A")
                .isActive(true)
                .build();

        recipient = User.builder()
                .id(2L)
                .email("friend@gmail.com")
                .fullName("Nguyen Van B")
                .isActive(true)
                .build();

        event = Event.builder()
                .id(10L)
                .title("Anh Trai Say Hi Concert")
                .venue("My Dinh")
                .status(EventStatus.PUBLISHED)
                .salesStartTime(Instant.now())
                .maxTicketsPerUser(4)
                .build();

        zone = Zone.builder()
                .id(20L)
                .event(event)
                .name("VIP A1")
                .zoneType(ZoneType.STANDING)
                .build();

        ticket = Ticket.builder()
                .id(100L)
                .ticketCode("TKT-10-OLD12345")
                .orderId(50L)
                .userId(1L)
                .zoneId(20L)
                .status(TicketStatus.ISSUED)
                .build();
    }

    @Test
    @DisplayName("Bước 2: Gửi yêu cầu chuyển vé thành công -> vé chuyển sang TRANSFERRING và gửi thông báo cho người nhận")
    void initiateTransfer_Success() {
        TransferTicketRequest request = TransferTicketRequest.builder()
                .recipientUserId(2L)
                .note("Tặng bạn vé VIP")
                .build();

        when(ticketRepository.findById(100L)).thenReturn(Optional.of(ticket));
        when(ticketTransferRepository.existsByTicketIdAndStatus(100L, TransferStatus.PENDING)).thenReturn(false);
        when(zoneRepository.findById(20L)).thenReturn(Optional.of(zone));
        when(userRepository.findById(1L)).thenReturn(Optional.of(sender));
        when(userService.resolveRecipientForTransfer(1L, 2L, null)).thenReturn(recipient);
        when(ticketRepository.countActiveTicketsByUserAndEvent(2L, 10L)).thenReturn(1L);
        when(ticketTransferRepository.countPendingIncomingByUserAndEvent(2L, 10L)).thenReturn(0L);
        when(ticketTransferRepository.save(any(TicketTransfer.class))).thenAnswer(inv -> {
            TicketTransfer saved = inv.getArgument(0);
            saved.setId(500L);
            return saved;
        });

        TicketTransferResponse response = ticketTransferService.initiateTransfer(1L, 100L, request);

        assertThat(response.getId()).isEqualTo(500L);
        assertThat(response.getStatus()).isEqualTo(TransferStatus.PENDING);
        assertThat(response.getToUserId()).isEqualTo(2L);
        assertThat(response.getToUserMaskedEmail()).isEqualTo("fri***@gmail.com");
        assertThat(ticket.getStatus()).isEqualTo(TicketStatus.TRANSFERRING);

        verify(rateLimiterService).checkLimit("transfer_create:1", 10, Duration.ofMinutes(1));
        verify(ticketRepository).save(ticket);
        verify(notificationService).sendNotification(
                eq(2L),
                eq("friend@gmail.com"),
                eq(NotificationType.TICKET_TRANSFER_RECEIVED),
                anyString(),
                contains("Nguyen Van A"),
                eq(500L));
        verify(lock).unlock();
    }

    @Test
    @DisplayName("Bước 2: Không thể chuyển vé khi người nhận đã đạt giới hạn maxTicketsPerUser")
    void initiateTransfer_RecipientLimitExceeded_Throws400() {
        TransferTicketRequest request = TransferTicketRequest.builder().recipientUserId(2L).build();

        when(ticketRepository.findById(100L)).thenReturn(Optional.of(ticket));
        when(ticketTransferRepository.existsByTicketIdAndStatus(100L, TransferStatus.PENDING)).thenReturn(false);
        when(zoneRepository.findById(20L)).thenReturn(Optional.of(zone));
        when(userRepository.findById(1L)).thenReturn(Optional.of(sender));
        when(userService.resolveRecipientForTransfer(1L, 2L, null)).thenReturn(recipient);
        when(ticketRepository.countActiveTicketsByUserAndEvent(2L, 10L)).thenReturn(3L);
        when(ticketTransferRepository.countPendingIncomingByUserAndEvent(2L, 10L)).thenReturn(1L);

        assertThatThrownBy(() -> ticketTransferService.initiateTransfer(1L, 100L, request))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.TICKET_LIMIT_EXCEEDED);

        verify(ticketTransferRepository, never()).save(any());
        assertThat(ticket.getStatus()).isEqualTo(TicketStatus.ISSUED);
    }

    @Test
    @DisplayName("Bước 2: Không thể chuyển vé đã CHECKED_IN")
    void initiateTransfer_CheckedInTicket_Throws400() {
        ticket.setStatus(TicketStatus.CHECKED_IN);
        TransferTicketRequest request = TransferTicketRequest.builder().recipientUserId(2L).build();

        when(ticketRepository.findById(100L)).thenReturn(Optional.of(ticket));

        assertThatThrownBy(() -> ticketTransferService.initiateTransfer(1L, 100L, request))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.TICKET_NOT_TRANSFERABLE);
    }

    @Test
    @DisplayName("Bước 3b: Người nhận chấp nhận chuyển vé -> đổi chủ sở hữu, trạng thái về ISSUED và sinh ticketCode mới")
    void acceptTransfer_Success() {
        ticket.setStatus(TicketStatus.TRANSFERRING);
        TicketTransfer transfer = TicketTransfer.builder()
                .id(500L)
                .ticketId(100L)
                .fromUserId(1L)
                .toUserId(2L)
                .status(TransferStatus.PENDING)
                .oldTicketCode("TKT-10-OLD12345")
                .expiresAt(Instant.now().plus(12, ChronoUnit.HOURS))
                .build();

        when(ticketTransferRepository.findById(500L)).thenReturn(Optional.of(transfer));
        when(ticketRepository.findById(100L)).thenReturn(Optional.of(ticket));
        when(userRepository.findById(2L)).thenReturn(Optional.of(recipient));
        when(userRepository.findById(1L)).thenReturn(Optional.of(sender));
        when(zoneRepository.findById(20L)).thenReturn(Optional.of(zone));
        when(ticketRepository.countActiveTicketsByUserAndEvent(2L, 10L)).thenReturn(0L);
        when(ticketTransferRepository.countOtherPendingIncomingByUserAndEvent(2L, 10L, 500L)).thenReturn(0L);
        when(ticketRepository.existsByTicketCode(anyString())).thenReturn(false);
        when(ticketTransferRepository.save(any(TicketTransfer.class))).thenAnswer(inv -> inv.getArgument(0));

        TicketTransferResponse response = ticketTransferService.acceptTransfer(2L, 500L);

        assertThat(response.getStatus()).isEqualTo(TransferStatus.ACCEPTED);
        assertThat(ticket.getUserId()).isEqualTo(2L);
        assertThat(ticket.getStatus()).isEqualTo(TicketStatus.ISSUED);
        assertThat(ticket.getTicketCode()).startsWith("TKT-10-").isNotEqualTo("TKT-10-OLD12345");
        assertThat(transfer.getNewTicketCode()).isEqualTo(ticket.getTicketCode());
        assertThat(response.getTicketCode()).isEqualTo(ticket.getTicketCode());

        verify(notificationService).sendNotification(
                eq(1L),
                eq("sender@gmail.com"),
                eq(NotificationType.TICKET_TRANSFER_ACCEPTED),
                anyString(),
                contains("Nguyen Van B"),
                eq(500L));
    }

    @Test
    @DisplayName("Bước 3c: Người nhận từ chối chuyển vé -> hoàn vé về ISSUED cho người gửi")
    void rejectTransfer_Success() {
        ticket.setStatus(TicketStatus.TRANSFERRING);
        TicketTransfer transfer = TicketTransfer.builder()
                .id(500L)
                .ticketId(100L)
                .fromUserId(1L)
                .toUserId(2L)
                .status(TransferStatus.PENDING)
                .oldTicketCode("TKT-10-OLD12345")
                .expiresAt(Instant.now().plus(12, ChronoUnit.HOURS))
                .build();

        when(ticketTransferRepository.findById(500L)).thenReturn(Optional.of(transfer));
        when(ticketRepository.findById(100L)).thenReturn(Optional.of(ticket));
        when(userRepository.findById(1L)).thenReturn(Optional.of(sender));
        when(userRepository.findById(2L)).thenReturn(Optional.of(recipient));
        when(zoneRepository.findById(20L)).thenReturn(Optional.of(zone));
        when(ticketTransferRepository.save(any(TicketTransfer.class))).thenAnswer(inv -> inv.getArgument(0));

        TicketTransferResponse response = ticketTransferService.rejectTransfer(2L, 500L);

        assertThat(response.getStatus()).isEqualTo(TransferStatus.REJECTED);
        assertThat(ticket.getUserId()).isEqualTo(1L);
        assertThat(ticket.getStatus()).isEqualTo(TicketStatus.ISSUED);
        assertThat(ticket.getTicketCode()).isEqualTo("TKT-10-OLD12345");

        verify(notificationService).sendNotification(
                eq(1L),
                eq("sender@gmail.com"),
                eq(NotificationType.TICKET_TRANSFER_REJECTED),
                anyString(),
                contains("từ chối"),
                eq(500L));
    }

    @Test
    @DisplayName("Chấp nhận yêu cầu đã quá hạn -> cập nhật EXPIRED, hoàn vé ISSUED cho người gửi và ném TRANSFER_EXPIRED")
    void acceptTransfer_Expired_MarksExpiredAndRestoresTicket() {
        ticket.setStatus(TicketStatus.TRANSFERRING);
        TicketTransfer transfer = TicketTransfer.builder()
                .id(500L)
                .ticketId(100L)
                .fromUserId(1L)
                .toUserId(2L)
                .status(TransferStatus.PENDING)
                .oldTicketCode("TKT-10-OLD12345")
                .expiresAt(Instant.now().minus(1, ChronoUnit.HOURS))
                .build();

        when(ticketTransferRepository.findById(500L)).thenReturn(Optional.of(transfer));
        when(ticketRepository.findById(100L)).thenReturn(Optional.of(ticket));
        when(userRepository.findById(1L)).thenReturn(Optional.of(sender));

        assertThatThrownBy(() -> ticketTransferService.acceptTransfer(2L, 500L))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.TRANSFER_EXPIRED);

        assertThat(transfer.getStatus()).isEqualTo(TransferStatus.EXPIRED);
        assertThat(ticket.getStatus()).isEqualTo(TicketStatus.ISSUED);
        assertThat(ticket.getUserId()).isEqualTo(1L);
    }
}

