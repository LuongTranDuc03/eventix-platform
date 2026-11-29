package com.eventix.modules.ticket.service;

import com.eventix.modules.event.entity.Zone;
import com.eventix.modules.event.entity.ZoneType;
import com.eventix.modules.event.repository.ZoneRepository;
import com.eventix.modules.payment.dto.TicketIssuanceEvent;
import com.eventix.modules.ticket.entity.Ticket;
import com.eventix.modules.ticket.repository.TicketRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TicketConsumerSeatedZoneTest {

    @Mock
    private TicketRepository ticketRepository;

    @Mock
    private ZoneRepository zoneRepository;

    @Mock
    private RedisTemplate<String, Object> redisTemplate;

    @Mock
    private ValueOperations<String, Object> valueOperations;

    @Mock
    private RedissonClient redissonClient;

    @Mock
    private RLock lock;

    @Mock
    private SeatAllocationService seatAllocationService;

    private TicketConsumer ticketConsumer;

    @BeforeEach
    void setUp() throws InterruptedException {
        lenient().when(redissonClient.getLock(anyString())).thenReturn(lock);
        lenient().when(lock.tryLock(anyLong(), anyLong(), any(TimeUnit.class))).thenReturn(true);
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        ticketConsumer = new TicketConsumer(
                ticketRepository,
                zoneRepository,
                redisTemplate,
                redissonClient,
                seatAllocationService
        );
    }

    @Test
    @DisplayName("SEATED Zone: Phân bổ ghế tuần tự A-01, A-02 qua Lua Script thành công")
    void testSeatedZone_AllocateSeats_Success() {
        Long orderId = 200L;
        Long zoneId = 1L;

        when(valueOperations.setIfAbsent(startsWith("idempotency:ticket:order:"), eq("PROCESSING"), any(Duration.class)))
                .thenReturn(Boolean.TRUE);
        when(ticketRepository.existsByOrderId(orderId)).thenReturn(false);

        Zone seatedZone = Zone.builder()
                .id(zoneId)
                .name("VIP Seated")
                .zoneType(ZoneType.SEATED)
                .build();
        when(zoneRepository.findById(zoneId)).thenReturn(Optional.of(seatedZone));

        // Giả lập Lua Script trả về 2 ghế liền kề A-01, A-02
        when(seatAllocationService.allocateSeats(zoneId, 2)).thenReturn(List.of("A-01", "A-02"));
        when(zoneRepository.decrementAvailableCapacity(zoneId, 2)).thenReturn(1);

        TicketIssuanceEvent event = TicketIssuanceEvent.builder()
                .orderId(orderId)
                .userId(1L)
                .eventId(10L)
                .zoneId(zoneId)
                .quantity(2)
                .build();

        ticketConsumer.handleTicketIssuance(event);

        // Kiểm tra 2 vé được lưu với đúng số ghế
        ArgumentCaptor<Ticket> ticketCaptor = ArgumentCaptor.forClass(Ticket.class);
        verify(ticketRepository, times(2)).save(ticketCaptor.capture());

        List<Ticket> savedTickets = ticketCaptor.getAllValues();
        assertThat(savedTickets.get(0).getSeatNumber()).isEqualTo("A-01");
        assertThat(savedTickets.get(1).getSeatNumber()).isEqualTo("A-02");
    }

    @Test
    @DisplayName("SEATED Zone: Hết ghế khả dụng trong Redis -> Ném ngoại lệ và không xuất vé")
    void testSeatedZone_OutOfSeats_ThrowsException() {
        Long orderId = 201L;
        Long zoneId = 1L;

        when(valueOperations.setIfAbsent(startsWith("idempotency:ticket:order:"), eq("PROCESSING"), any(Duration.class)))
                .thenReturn(Boolean.TRUE);
        when(ticketRepository.existsByOrderId(orderId)).thenReturn(false);

        Zone seatedZone = Zone.builder()
                .id(zoneId)
                .name("VIP Seated")
                .zoneType(ZoneType.SEATED)
                .build();
        when(zoneRepository.findById(zoneId)).thenReturn(Optional.of(seatedZone));

        // Giả lập Lua Script trả về null (không đủ ghế)
        when(seatAllocationService.allocateSeats(zoneId, 2)).thenReturn(null);

        TicketIssuanceEvent event = TicketIssuanceEvent.builder()
                .orderId(orderId)
                .userId(1L)
                .eventId(10L)
                .zoneId(zoneId)
                .quantity(2)
                .build();

        assertThatThrownBy(() -> ticketConsumer.handleTicketIssuance(event))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Không đủ ghế khả dụng");

        verify(ticketRepository, never()).save(any(Ticket.class));
    }

    @Test
    @DisplayName("SEATED Zone: Rollback ghế về Redis List nếu gặp lỗi trong quá trình lưu vé")
    void testSeatedZone_ExceptionDuringSave_RollbacksSeats() {
        Long orderId = 202L;
        Long zoneId = 1L;

        when(valueOperations.setIfAbsent(startsWith("idempotency:ticket:order:"), eq("PROCESSING"), any(Duration.class)))
                .thenReturn(Boolean.TRUE);
        when(ticketRepository.existsByOrderId(orderId)).thenReturn(false);

        Zone seatedZone = Zone.builder()
                .id(zoneId)
                .name("VIP Seated")
                .zoneType(ZoneType.SEATED)
                .build();
        when(zoneRepository.findById(zoneId)).thenReturn(Optional.of(seatedZone));

        List<String> allocated = List.of("A-03", "A-04");
        when(seatAllocationService.allocateSeats(zoneId, 2)).thenReturn(allocated);

        // Cố tình gây lỗi DB khi save vé thứ 1
        when(ticketRepository.save(any(Ticket.class))).thenThrow(new RuntimeException("Database error!"));

        TicketIssuanceEvent event = TicketIssuanceEvent.builder()
                .orderId(orderId)
                .userId(1L)
                .eventId(10L)
                .zoneId(zoneId)
                .quantity(2)
                .build();

        assertThatThrownBy(() -> ticketConsumer.handleTicketIssuance(event))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("Database error!");

        // Kiểm tra đã gọi rollback ghế về Redis
        verify(seatAllocationService, times(1)).rollbackSeats(zoneId, allocated);
    }
}
