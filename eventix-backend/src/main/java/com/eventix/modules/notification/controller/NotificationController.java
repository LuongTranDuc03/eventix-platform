package com.eventix.modules.notification.controller;

import com.eventix.common.dto.ApiResponse;
import com.eventix.config.security.SecurityUtils;
import com.eventix.modules.notification.dto.NotificationResponse;
import com.eventix.modules.notification.service.NotificationService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/notifications")
@RequiredArgsConstructor
public class NotificationController {

    private final NotificationService notificationService;
    private final SecurityUtils securityUtils;

    @GetMapping
    public ApiResponse<List<NotificationResponse>> getMyNotifications(
            @RequestParam(defaultValue = "false") boolean unreadOnly,
            HttpServletRequest httpRequest) {
        Long userId = securityUtils.extractCurrentUserId(httpRequest);
        return ApiResponse.ok("Lấy danh sách thông báo thành công",
                notificationService.getMyNotifications(userId, unreadOnly));
    }

    @GetMapping("/unread-count")
    public ApiResponse<Long> getUnreadCount(HttpServletRequest httpRequest) {
        Long userId = securityUtils.extractCurrentUserId(httpRequest);
        return ApiResponse.ok("Lấy số thông báo chưa đọc thành công",
                notificationService.getUnreadCount(userId));
    }

    @PatchMapping("/{id}/read")
    public ApiResponse<NotificationResponse> markAsRead(
            @PathVariable Long id,
            HttpServletRequest httpRequest) {
        Long userId = securityUtils.extractCurrentUserId(httpRequest);
        return ApiResponse.ok("Đánh dấu đã đọc thành công",
                notificationService.markAsRead(userId, id));
    }

    @PatchMapping("/read-all")
    public ApiResponse<Void> markAllAsRead(HttpServletRequest httpRequest) {
        Long userId = securityUtils.extractCurrentUserId(httpRequest);
        notificationService.markAllAsRead(userId);
        return ApiResponse.ok("Đã đánh dấu tất cả thông báo là đã đọc", null);
    }
}

