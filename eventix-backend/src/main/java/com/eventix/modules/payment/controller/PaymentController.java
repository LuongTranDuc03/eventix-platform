package com.eventix.modules.payment.controller;

import com.eventix.common.dto.ApiResponse;
import com.eventix.config.security.SecurityUtils;
import com.eventix.modules.payment.service.PaymentService;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;

import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/payments")
@RequiredArgsConstructor
public class PaymentController {

    private final PaymentService paymentService;
    private final SecurityUtils securityUtils;

    // API Giả lập thanh toán thành công cho đơn hàng
    @PostMapping("/simulate/{orderId}")
    public ApiResponse<Void> simulatePayment(@PathVariable Long orderId, HttpServletRequest httpRequest) {
        Long userId = securityUtils.extractCurrentUserId(httpRequest);

        paymentService.simulatePaymentSuccess(userId, orderId);
        return ApiResponse.ok("Thanh toán thành công. Hệ thống đang tiến hành xuất vé...", null);
    }
}