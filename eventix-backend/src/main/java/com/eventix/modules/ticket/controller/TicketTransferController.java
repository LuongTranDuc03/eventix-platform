package com.eventix.modules.ticket.controller;

import com.eventix.common.dto.ApiResponse;
import com.eventix.config.security.SecurityUtils;
import com.eventix.modules.ticket.dto.TicketTransferResponse;
import com.eventix.modules.ticket.entity.TransferStatus;
import com.eventix.modules.ticket.service.TicketTransferService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/transfers")
@RequiredArgsConstructor
public class TicketTransferController {

    private final TicketTransferService ticketTransferService;
    private final SecurityUtils securityUtils;

    // Bước 3a: Danh sách lời mời nhận vé của người nhận (User B)
    @GetMapping("/incoming")
    public ApiResponse<List<TicketTransferResponse>> getIncomingTransfers(
            @RequestParam(required = false) TransferStatus status,
            HttpServletRequest httpRequest) {
        Long currentUserId = securityUtils.extractCurrentUserId(httpRequest);
        return ApiResponse.ok("Lấy danh sách lời mời nhận vé thành công",
                ticketTransferService.getIncomingTransfers(currentUserId, status));
    }

    // Danh sách yêu cầu chuyển vé đã gửi đi của người gửi (User A)
    @GetMapping("/outgoing")
    public ApiResponse<List<TicketTransferResponse>> getOutgoingTransfers(
            @RequestParam(required = false) TransferStatus status,
            HttpServletRequest httpRequest) {
        Long currentUserId = securityUtils.extractCurrentUserId(httpRequest);
        return ApiResponse.ok("Lấy danh sách yêu cầu chuyển vé đã gửi thành công",
                ticketTransferService.getOutgoingTransfers(currentUserId, status));
    }

    // Bước 3b: Người nhận chấp nhận nhận vé -> đổi chủ sở hữu & cấp mã QR mới
    @PostMapping("/{id}/accept")
    public ApiResponse<TicketTransferResponse> acceptTransfer(
            @PathVariable Long id,
            HttpServletRequest httpRequest) {
        Long currentUserId = securityUtils.extractCurrentUserId(httpRequest);
        return ApiResponse.ok("Chấp nhận nhận vé thành công! Mã QR mới đã được cấp vào ví của bạn.",
                ticketTransferService.acceptTransfer(currentUserId, id));
    }

    // Bước 3c: Người nhận từ chối nhận vé -> trả vé về cho người gửi
    @PostMapping("/{id}/reject")
    public ApiResponse<TicketTransferResponse> rejectTransfer(
            @PathVariable Long id,
            HttpServletRequest httpRequest) {
        Long currentUserId = securityUtils.extractCurrentUserId(httpRequest);
        return ApiResponse.ok("Đã từ chối nhận vé. Vé đã được hoàn về cho người gửi.",
                ticketTransferService.rejectTransfer(currentUserId, id));
    }

    // Người gửi thu hồi lời mời chuyển vé khi người nhận chưa phản hồi
    @PostMapping("/{id}/cancel")
    public ApiResponse<TicketTransferResponse> cancelTransfer(
            @PathVariable Long id,
            HttpServletRequest httpRequest) {
        Long currentUserId = securityUtils.extractCurrentUserId(httpRequest);
        return ApiResponse.ok("Đã hủy yêu cầu chuyển vé thành công.",
                ticketTransferService.cancelTransfer(currentUserId, id));
    }
}

