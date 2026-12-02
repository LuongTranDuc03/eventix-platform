package com.eventix.modules.order.service;

import com.eventix.common.exception.AppException;
import com.eventix.common.exception.ErrorCode;
import com.eventix.modules.event.entity.Event;
import com.eventix.modules.event.entity.EventStatus;
import com.eventix.modules.event.entity.Zone;
import com.eventix.modules.event.repository.EventRepository;
import com.eventix.modules.event.repository.ZoneRepository;
import com.eventix.modules.order.dto.HoldTicketRequest;
import com.eventix.modules.order.dto.OrderResponse;
import com.eventix.modules.order.entity.Order;
import com.eventix.modules.order.entity.OrderStatus;
import com.eventix.modules.order.repository.OrderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.amqp.core.MessagePostProcessor;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class OrderServiceTest {

    @Mock
    private OrderRepository orderRepository;
    @Mock
    private EventRepository eventRepository;
    @Mock
    private ZoneRepository zoneRepository;
    @Mock
    private RedisTemplate<String, Object> redisTemplate;
    @Mock
    private RedissonClient redissonClient;
    @Mock
    private WaitingRoomService waitingRoomService;
    @Mock
    private RabbitTemplate rabbitTemplate;
    @Mock
    private RLock lock;
    @Mock
    private ValueOperations<String, Object> valueOperations;

    @InjectMocks
    private OrderService orderService;

    private Event event;
    private Zone zone;
    private HoldTicketRequest request;

    @BeforeEach
    void setUp() throws InterruptedException {
        lenient().when(redissonClient.getLock(anyString())).thenReturn(lock);
        lenient().when(lock.tryLock(anyLong(), anyLong(), eq(TimeUnit.SECONDS))).thenReturn(true);
        lenient().when(lock.isHeldByCurrentThread()).thenReturn(true);
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        event = Event.builder()
                .id(1L)
                .status(EventStatus.PUBLISHED)
                .salesStartTime(Instant.now().minus(1, ChronoUnit.HOURS))
                .salesEndTime(Instant.now().plus(1, ChronoUnit.DAYS))
                .maxTicketsPerUser(4)
                .build();

        zone = Zone.builder()
                .id(10L)
                .event(event)
                .name("VIP")
                .price(new BigDecimal("1000000"))
                .build();

        request = new HoldTicketRequest();
        request.setEventId(1L);
        request.setZoneId(10L);
        request.setQuantity(2);
        request.setPassToken("valid-pass-token");
    }

    @Test
    @DisplayName("Giữ vé thành công -> Phải tiêu hủy passToken (consumePassToken)")
    void holdTickets_Success_ConsumesPassToken() {
        when(waitingRoomService.validatePassToken(1L, 5L, "valid-pass-token")).thenReturn(true);
        when(orderRepository.existsByUserIdAndStatus(5L, OrderStatus.PENDING)).thenReturn(false);
        when(eventRepository.findById(1L)).thenReturn(Optional.of(event));
        when(zoneRepository.findById(10L)).thenReturn(Optional.of(zone));
        when(orderRepository.sumQuantityByUserIdAndEventId(5L, 1L)).thenReturn(0);
        when(redisTemplate.execute(any(RedisScript.class), eq(List.of("zone:stock:10")), eq(2))).thenReturn(10L);
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> {
            Order o = inv.getArgument(0);
            o.setId(99L);
            return o;
        });

        OrderResponse res = orderService.holdTickets(5L, request);

        assertThat(res.getId()).isEqualTo(99L);
        verify(waitingRoomService).consumePassToken(1L, 5L);
        verify(rabbitTemplate).convertAndSend(anyString(), anyString(), any(Object.class), any(MessagePostProcessor.class));
        verify(lock).unlock();
    }

    @Test
    @DisplayName("Giữ vé thất bại do hết vé (ZONE_SOLD_OUT) -> Không tiêu hủy passToken của user")
    void holdTickets_SoldOut_DoesNotConsumePassToken() {
        when(waitingRoomService.validatePassToken(1L, 5L, "valid-pass-token")).thenReturn(true);
        when(orderRepository.existsByUserIdAndStatus(5L, OrderStatus.PENDING)).thenReturn(false);
        when(eventRepository.findById(1L)).thenReturn(Optional.of(event));
        when(zoneRepository.findById(10L)).thenReturn(Optional.of(zone));
        when(orderRepository.sumQuantityByUserIdAndEventId(5L, 1L)).thenReturn(0);
        when(redisTemplate.execute(any(RedisScript.class), eq(List.of("zone:stock:10")), eq(2))).thenReturn(-2L);

        assertThatThrownBy(() -> orderService.holdTickets(5L, request))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.ZONE_SOLD_OUT);

        verify(waitingRoomService, never()).consumePassToken(anyLong(), anyLong());
        verify(lock).unlock();
    }

    @Test
    @DisplayName("Sự kiện chưa PUBLISHED (DRAFT) -> Chặn INVALID_REQUEST và không trừ kho Redis")
    void holdTickets_EventNotPublished_ThrowsInvalidRequest() {
        event.setStatus(EventStatus.DRAFT);
        when(waitingRoomService.validatePassToken(1L, 5L, "valid-pass-token")).thenReturn(true);
        when(orderRepository.existsByUserIdAndStatus(5L, OrderStatus.PENDING)).thenReturn(false);
        when(eventRepository.findById(1L)).thenReturn(Optional.of(event));

        assertThatThrownBy(() -> orderService.holdTickets(5L, request))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_REQUEST);

        verify(redisTemplate, never()).execute(any(RedisScript.class), anyList(), any());
        verify(waitingRoomService, never()).consumePassToken(anyLong(), anyLong());
        verify(lock).unlock();
    }

    @Test
    @DisplayName("Chưa tới salesStartTime -> Chặn INVALID_REQUEST và không trừ kho Redis")
    void holdTickets_BeforeSalesStartTime_ThrowsInvalidRequest() {
        event.setSalesStartTime(Instant.now().plus(2, ChronoUnit.HOURS));
        when(waitingRoomService.validatePassToken(1L, 5L, "valid-pass-token")).thenReturn(true);
        when(orderRepository.existsByUserIdAndStatus(5L, OrderStatus.PENDING)).thenReturn(false);
        when(eventRepository.findById(1L)).thenReturn(Optional.of(event));

        assertThatThrownBy(() -> orderService.holdTickets(5L, request))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_REQUEST);

        verify(redisTemplate, never()).execute(any(RedisScript.class), anyList(), any());
        verify(lock).unlock();
    }

    @Test
    @DisplayName("Đã quá salesEndTime -> Chặn INVALID_REQUEST và không trừ kho Redis")
    void holdTickets_AfterSalesEndTime_ThrowsInvalidRequest() {
        event.setSalesEndTime(Instant.now().minus(1, ChronoUnit.MINUTES));
        when(waitingRoomService.validatePassToken(1L, 5L, "valid-pass-token")).thenReturn(true);
        when(orderRepository.existsByUserIdAndStatus(5L, OrderStatus.PENDING)).thenReturn(false);
        when(eventRepository.findById(1L)).thenReturn(Optional.of(event));

        assertThatThrownBy(() -> orderService.holdTickets(5L, request))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_REQUEST);

        verify(redisTemplate, never()).execute(any(RedisScript.class), anyList(), any());
        verify(lock).unlock();
    }
}
