package com.eventix.modules.order.controller;

import com.eventix.common.dto.ApiResponse;
import com.eventix.common.exception.AppException;
import com.eventix.common.exception.ErrorCode;
import com.eventix.config.security.SecurityUtils;
import com.eventix.modules.order.dto.HoldTicketRequest;
import com.eventix.modules.order.dto.OrderResponse;
import com.eventix.modules.order.service.OrderService;
import com.eventix.modules.order.service.WaitingRoomService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/orders")
@RequiredArgsConstructor
public class OrderController {

    private final OrderService orderService;
    private final WaitingRoomService waitingRoomService;
    private final SecurityUtils securityUtils;

    // 1. API Khách hàng tham gia phòng chờ ảo
    @PostMapping("/queue/join")
    public ApiResponse<Long> joinQueue(@RequestParam Long eventId, HttpServletRequest httpRequest) {
        Long userId = securityUtils.extractCurrentUserId(httpRequest);
        Long position = waitingRoomService.joinQueue(eventId, userId);
        return ApiResponse.ok("Đã vào hàng đợi thành công", position);
    }

    // 1b. API Kiểm tra vị trí hiện tại trong phòng chờ (0 = đã có pass token, -1 = chưa vào hàng đợi)
    @GetMapping("/queue/position")
    public ApiResponse<Long> getQueuePosition(@RequestParam Long eventId, HttpServletRequest httpRequest) {
        Long userId = securityUtils.extractCurrentUserId(httpRequest);
        Long position = waitingRoomService.getQueuePosition(eventId, userId);
        return ApiResponse.ok("Lấy vị trí hàng đợi thành công", position);
    }

    // 2. API Cấp/Nhận Token phòng chờ (Chặn lấy hộ người khác và chặn nhảy cóc chưa xếp hàng)
    @PostMapping("/queue/pass")
    public ApiResponse<String> getPassToken(
            @RequestParam Long eventId,
            @RequestParam(required = false) Long userId,
            HttpServletRequest httpRequest,
            Authentication authentication) {
        Long currentUserId = securityUtils.extractCurrentUserId(httpRequest);
        boolean isAdmin = authentication != null && authentication.getAuthorities().stream()
                .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));

        if (userId != null && !userId.equals(currentUserId) && !isAdmin) {
            throw new AppException(ErrorCode.FORBIDDEN, "Bạn không có quyền lấy token phòng chờ cho người dùng khác");
        }

        Long targetUserId = (userId != null) ? userId : currentUserId;
        String token = waitingRoomService.generatePassToken(eventId, targetUserId, isAdmin);
        return ApiResponse.ok("Cấp token thông hành phòng chờ thành công", token);
    }

    // 3. API Core Giữ vé (Hold Ticket) chịu tải cao
    @PostMapping("/hold")
    public ApiResponse<OrderResponse> holdTickets(@Valid @RequestBody HoldTicketRequest request,
            HttpServletRequest httpRequest) {
        Long userId = securityUtils.extractCurrentUserId(httpRequest);
        return ApiResponse.ok("Giữ vé thành công. Vui lòng thanh toán trong 10 phút",
                orderService.holdTickets(userId, request));
    }

    // 4. API Hủy đơn hàng
    @DeleteMapping("/{orderId}")
    public ApiResponse<Void> cancelOrder(@PathVariable Long orderId, HttpServletRequest httpRequest) {
        Long userId = securityUtils.extractCurrentUserId(httpRequest);
        orderService.cancelOrder(userId, orderId);
        return ApiResponse.ok("Hủy đơn hàng thành công và đã hoàn trả kho", null);
    }

    // 5. API Lấy thông tin chi tiết đơn hàng
    @GetMapping("/{orderId}")
    public ApiResponse<OrderResponse> getOrderById(@PathVariable Long orderId, HttpServletRequest httpRequest) {
        Long userId = securityUtils.extractCurrentUserId(httpRequest);
        return ApiResponse.ok("Lấy thông tin đơn hàng thành công", orderService.getOrderById(userId, orderId));
    }
}
