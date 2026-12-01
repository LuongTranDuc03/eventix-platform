package com.eventix.modules.auth.controller;

import com.eventix.common.dto.ApiResponse;
import com.eventix.config.security.SecurityUtils;
import com.eventix.modules.auth.dto.TransferLookupResponse;
import com.eventix.modules.auth.service.UserService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/users")
@RequiredArgsConstructor
public class UserController {

    private final UserService userService;
    private final SecurityUtils securityUtils;

    // Bước 1: Kiểm tra tài khoản người nhận trước khi xác nhận chuyển vé
    @GetMapping("/transfer-lookup")
    public ApiResponse<TransferLookupResponse> lookupTransferRecipient(
            @RequestParam String identifier,
            HttpServletRequest httpRequest) {
        Long currentUserId = securityUtils.extractCurrentUserId(httpRequest);
        TransferLookupResponse result = userService.lookupTransferRecipient(currentUserId, identifier);
        return ApiResponse.ok("Tìm thấy tài khoản người nhận hợp lệ", result);
    }
}

