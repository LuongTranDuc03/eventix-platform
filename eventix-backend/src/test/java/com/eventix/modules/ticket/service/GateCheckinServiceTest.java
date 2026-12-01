package com.eventix.modules.ticket.service;

import com.eventix.common.exception.AppException;
import com.eventix.common.exception.ErrorCode;
import com.eventix.modules.ticket.entity.Ticket;
import com.eventix.modules.ticket.entity.TicketStatus;
import com.eventix.modules.ticket.repository.TicketRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;

import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class GateCheckinServiceTest {

    @Mock
    private TicketRepository ticketRepository;

    @Mock
    private RedissonClient redissonClient;

    @Mock
    private RLock lock;

    @InjectMocks
    private GateCheckinService gateCheckinService;

    private final String ticketCode = "EVTX-123456";
    private final Long staffId = 99L;

    @BeforeEach
    void setUp() {
        lenient().when(redissonClient.getLock(anyString())).thenReturn(lock);
    }

    @Test
    @DisplayName("Check-in thành công khi vé hợp lệ và lấy được lock")
    void scanTicket_Success() throws InterruptedException {
        when(lock.tryLock(anyLong(), anyLong(), eq(TimeUnit.SECONDS))).thenReturn(true);
        when(lock.isHeldByCurrentThread()).thenReturn(true);

        Ticket ticket = new Ticket();
        ticket.setTicketCode(ticketCode);
        ticket.setStatus(TicketStatus.ISSUED);

        when(ticketRepository.findByTicketCode(ticketCode)).thenReturn(Optional.of(ticket));

        String result = gateCheckinService.scanTicket(ticketCode, staffId);

        assertThat(result).contains("CHECK-IN THÀNH CÔNG");
        assertThat(ticket.getStatus()).isEqualTo(TicketStatus.CHECKED_IN);
        assertThat(ticket.getCheckedInBy()).isEqualTo(staffId);
        verify(ticketRepository).save(ticket);
        verify(lock).unlock();
    }

    @Test
    @DisplayName("Race condition: Không lấy được lock (cổng khác đang xử lý) -> Báo lỗi xung đột")
    void scanTicket_Conflict_ThrowsException() throws InterruptedException {
        when(lock.tryLock(anyLong(), anyLong(), eq(TimeUnit.SECONDS))).thenReturn(false);

        assertThatThrownBy(() -> gateCheckinService.scanTicket(ticketCode, staffId))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.OPTIMISTIC_LOCK_CONFLICT);

        verify(ticketRepository, never()).findByTicketCode(anyString());
        verify(lock, never()).unlock();
    }

    @Test
    @DisplayName("Vé đã quét trước đó -> Ném ngoại lệ FORBIDDEN (Quét trùng)")
    void scanTicket_AlreadyCheckedIn_ThrowsException() throws InterruptedException {
        when(lock.tryLock(anyLong(), anyLong(), eq(TimeUnit.SECONDS))).thenReturn(true);
        when(lock.isHeldByCurrentThread()).thenReturn(true);

        Ticket ticket = new Ticket();
        ticket.setTicketCode(ticketCode);
        ticket.setStatus(TicketStatus.CHECKED_IN);
        ticket.setCheckedInAt(Instant.now());
        ticket.setCheckedInBy(100L);

        when(ticketRepository.findByTicketCode(ticketCode)).thenReturn(Optional.of(ticket));

        assertThatThrownBy(() -> gateCheckinService.scanTicket(ticketCode, staffId))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.FORBIDDEN);

        verify(ticketRepository, never()).save(any(Ticket.class));
        verify(lock).unlock();
    }

    @Test
    @DisplayName("Vé đang chuyển nhượng (TRANSFERRING) -> Ném ngoại lệ FORBIDDEN không cho check-in")
    void scanTicket_Transferring_ThrowsException() throws InterruptedException {
        when(lock.tryLock(anyLong(), anyLong(), eq(TimeUnit.SECONDS))).thenReturn(true);
        when(lock.isHeldByCurrentThread()).thenReturn(true);

        Ticket ticket = new Ticket();
        ticket.setTicketCode(ticketCode);
        ticket.setStatus(TicketStatus.TRANSFERRING);

        when(ticketRepository.findByTicketCode(ticketCode)).thenReturn(Optional.of(ticket));

        assertThatThrownBy(() -> gateCheckinService.scanTicket(ticketCode, staffId))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.FORBIDDEN);

        verify(ticketRepository, never()).save(any(Ticket.class));
        verify(lock).unlock();
    }
}
