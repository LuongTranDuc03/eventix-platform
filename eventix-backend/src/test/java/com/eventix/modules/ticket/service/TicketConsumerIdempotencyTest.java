package com.eventix.modules.ticket.service;

import com.eventix.modules.event.repository.ZoneRepository;
import com.eventix.modules.payment.dto.TicketIssuanceEvent;
import com.eventix.modules.ticket.entity.Ticket;
import com.eventix.modules.ticket.repository.TicketRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TicketConsumerIdempotencyTest {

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

        ticketConsumer = new TicketConsumer(ticketRepository, zoneRepository, redisTemplate, redissonClient, seatAllocationService);
    }

    @Test
    @DisplayName("Kịch bản 1: Message lần đầu đến -> Xuất vé thành công và trừ kho DB")
    void testFirstMessageProcessing_Success() {
        // GIVEN: Lần đầu tiên, Redis key chưa có (setIfAbsent = true) và DB chưa có vé (existsByOrderId = false)
        when(valueOperations.setIfAbsent(startsWith("idempotency:ticket:order:"), eq("PROCESSING"), any(Duration.class)))
                .thenReturn(Boolean.TRUE);
        when(ticketRepository.existsByOrderId(100L)).thenReturn(false);
        when(zoneRepository.decrementAvailableCapacity(1L, 2)).thenReturn(1);

        TicketIssuanceEvent event = TicketIssuanceEvent.builder()
                .orderId(100L)
                .userId(1L)
                .eventId(10L)
                .zoneId(1L)
                .quantity(2)
                .build();

        // WHEN: Consumer nhận message
        ticketConsumer.handleTicketIssuance(event);

        // THEN:
        // 1. Phải lưu đúng 2 vé vào Database
        verify(ticketRepository, times(2)).save(any(Ticket.class));
        // 2. Phải trừ kho trong DB 1 lần
        verify(zoneRepository, times(1)).decrementAvailableCapacity(1L, 2);
        // 3. Phải đánh dấu COMPLETED trên Redis
        verify(valueOperations, times(1)).set(startsWith("idempotency:ticket:order:"), eq("COMPLETED"), any(Duration.class));
    }

    @Test
    @DisplayName("Kịch bản 2: RabbitMQ gửi lại message trùng (At-least-once) -> Bị chặn bởi Redis Idempotency Key")
    void testDuplicateMessage_BlockedByRedisIdempotencyKey() {
        // GIVEN: Message thứ 2 đến, Redis báo key đã tồn tại (setIfAbsent = false)
        when(valueOperations.setIfAbsent(startsWith("idempotency:ticket:order:"), eq("PROCESSING"), any(Duration.class)))
                .thenReturn(Boolean.FALSE);

        TicketIssuanceEvent duplicateEvent = TicketIssuanceEvent.builder()
                .orderId(100L)
                .userId(1L)
                .eventId(10L)
                .zoneId(1L)
                .quantity(2)
                .build();

        // WHEN: Consumer nhận lại message trùng
        ticketConsumer.handleTicketIssuance(duplicateEvent);

        // THEN: Không được sinh thêm bất kỳ vé nào và không được trừ kho DB lần 2
        verify(ticketRepository, never()).save(any(Ticket.class));
        verify(zoneRepository, never()).decrementAvailableCapacity(anyLong(), anyInt());
        verify(ticketRepository, never()).existsByOrderId(anyLong());
    }

    @Test
    @DisplayName("Kịch bản 3: Redis bị crash/restart mất key, nhưng DB đã có vé -> Bị chặn bởi Database Check")
    void testDuplicateMessage_BlockedByDatabaseCheck() {
        // GIVEN: Redis bị rớt key nên setIfAbsent trả về true, nhưng DB đã có vé của order đó rồi
        when(valueOperations.setIfAbsent(startsWith("idempotency:ticket:order:"), eq("PROCESSING"), any(Duration.class)))
                .thenReturn(Boolean.TRUE);
        when(ticketRepository.existsByOrderId(100L)).thenReturn(true);

        TicketIssuanceEvent duplicateEvent = TicketIssuanceEvent.builder()
                .orderId(100L)
                .userId(1L)
                .eventId(10L)
                .zoneId(1L)
                .quantity(2)
                .build();

        // WHEN: Consumer nhận message
        ticketConsumer.handleTicketIssuance(duplicateEvent);

        // THEN: Chốt chặn DB kích hoạt -> Không lưu thêm vé, không trừ kho DB
        verify(ticketRepository, never()).save(any(Ticket.class));
        verify(zoneRepository, never()).decrementAvailableCapacity(anyLong(), anyInt());
    }
}
