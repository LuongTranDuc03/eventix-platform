package com.eventix.modules.payment.service;

import com.eventix.common.exception.AppException;
import com.eventix.common.exception.ErrorCode;
import com.eventix.config.rabbitmq.RabbitMQConfig;
import com.eventix.modules.order.entity.Order;
import com.eventix.modules.order.entity.OrderStatus;
import com.eventix.modules.order.repository.OrderRepository;
import com.eventix.modules.payment.dto.TicketIssuanceEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.data.redis.core.RedisTemplate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PaymentServiceTest {

    @Mock
    private OrderRepository orderRepository;

    @Mock
    private RedisTemplate<String, Object> redisTemplate;

    @Mock
    private RabbitTemplate rabbitTemplate;

    @Mock
    private RedissonClient redissonClient;

    @Mock
    private RLock lock;

    @InjectMocks
    private PaymentService paymentService;

    private Order pendingOrder;

    @BeforeEach
    void setUp() throws InterruptedException {
        lenient().when(redissonClient.getLock(anyString())).thenReturn(lock);
        lenient().when(lock.tryLock(anyLong(), anyLong(), eq(TimeUnit.SECONDS))).thenReturn(true);
        lenient().when(lock.isHeldByCurrentThread()).thenReturn(true);

        pendingOrder = Order.builder()
                .id(100L)
                .orderCode("ORD-TEST-100")
                .userId(1L)
                .eventId(10L)
                .zoneId(20L)
                .quantity(2)
                .status(OrderStatus.PENDING)
                .expiresAt(Instant.now().plus(5, ChronoUnit.MINUTES))
                .build();
    }

    @Test
    @DisplayName("Chủ đơn hàng thanh toán đơn PENDING còn hạn -> Thành công, đổi PAID và bắn RabbitMQ")
    void simulatePaymentSuccess_OwnerValidOrder_Success() {
        when(orderRepository.findById(100L)).thenReturn(Optional.of(pendingOrder));

        paymentService.simulatePaymentSuccess(1L, 100L);

        assertThat(pendingOrder.getStatus()).isEqualTo(OrderStatus.PAID);
        verify(orderRepository).save(pendingOrder);
        verify(redisTemplate).delete("order:hold:100");

        ArgumentCaptor<TicketIssuanceEvent> eventCaptor = ArgumentCaptor.forClass(TicketIssuanceEvent.class);
        verify(rabbitTemplate).convertAndSend(
                eq(RabbitMQConfig.TICKET_EXCHANGE),
                eq(RabbitMQConfig.TICKET_ROUTING_KEY),
                eventCaptor.capture());

        TicketIssuanceEvent sentEvent = eventCaptor.getValue();
        assertThat(sentEvent.getOrderId()).isEqualTo(100L);
        assertThat(sentEvent.getUserId()).isEqualTo(1L);
        assertThat(sentEvent.getQuantity()).isEqualTo(2);
        verify(lock).unlock();
    }

    @Test
    @DisplayName("Người khác cố tình thanh toán hộ đơn hàng -> Ném FORBIDDEN (403), không lưu DB hay bắn RabbitMQ")
    void simulatePaymentSuccess_WrongUser_ThrowsForbidden() {
        when(orderRepository.findById(100L)).thenReturn(Optional.of(pendingOrder));

        assertThatThrownBy(() -> paymentService.simulatePaymentSuccess(2L, 100L))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.FORBIDDEN);

        assertThat(pendingOrder.getStatus()).isEqualTo(OrderStatus.PENDING);
        verify(orderRepository, never()).save(any());
        verify(redisTemplate, never()).delete(anyString());
        verify(rabbitTemplate, never()).convertAndSend(anyString(), anyString(), any(Object.class));
        verify(lock).unlock();
    }

    @Test
    @DisplayName("Người khác gọi thanh toán đơn đã quá hạn -> Bị chặn FORBIDDEN trước, không làm thay đổi trạng thái EXPIRED")
    void simulatePaymentSuccess_WrongUserOnExpiredOrder_ThrowsForbiddenWithoutMutation() {
        pendingOrder.setExpiresAt(Instant.now().minus(1, ChronoUnit.MINUTES));
        when(orderRepository.findById(100L)).thenReturn(Optional.of(pendingOrder));

        assertThatThrownBy(() -> paymentService.simulatePaymentSuccess(2L, 100L))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.FORBIDDEN);

        assertThat(pendingOrder.getStatus()).isEqualTo(OrderStatus.PENDING);
        verify(orderRepository, never()).save(any());
        verify(lock).unlock();
    }

    @Test
    @DisplayName("Đơn hàng đã quá hạn 10 phút -> Chủ đơn nhận ORDER_EXPIRED (410) và đơn chuyển sang EXPIRED")
    void simulatePaymentSuccess_ExpiredOrder_ThrowsOrderExpired() {
        pendingOrder.setExpiresAt(Instant.now().minus(1, ChronoUnit.MINUTES));
        when(orderRepository.findById(100L)).thenReturn(Optional.of(pendingOrder));

        assertThatThrownBy(() -> paymentService.simulatePaymentSuccess(1L, 100L))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.ORDER_EXPIRED);

        assertThat(pendingOrder.getStatus()).isEqualTo(OrderStatus.EXPIRED);
        verify(orderRepository).save(pendingOrder);
        verify(rabbitTemplate, never()).convertAndSend(anyString(), anyString(), any(Object.class));
        verify(lock).unlock();
    }

    @Test
    @DisplayName("Đơn hàng không ở trạng thái PENDING -> Ném INVALID_REQUEST (400)")
    void simulatePaymentSuccess_OrderNotPending_ThrowsInvalidRequest() {
        pendingOrder.setStatus(OrderStatus.PAID);
        when(orderRepository.findById(100L)).thenReturn(Optional.of(pendingOrder));

        assertThatThrownBy(() -> paymentService.simulatePaymentSuccess(1L, 100L))
                .isInstanceOf(AppException.class)
                .hasFieldOrPropertyWithValue("errorCode", ErrorCode.INVALID_REQUEST);

        verify(orderRepository, never()).save(any());
        verify(lock).unlock();
    }
}

