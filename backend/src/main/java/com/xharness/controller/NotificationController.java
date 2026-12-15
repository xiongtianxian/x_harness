package com.xharness.controller;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.xharness.common.Result;
import com.xharness.entity.Notification;
import com.xharness.security.AccessService;
import com.xharness.service.NotificationService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/** 我的站内通知 */
@RestController
@RequestMapping("/notifications")
@RequiredArgsConstructor
public class NotificationController {

    private final NotificationService notificationService;
    private final AccessService access;

    @GetMapping
    public Result<Page<Notification>> page(@RequestParam(defaultValue = "false") boolean unreadOnly,
                                           @RequestParam(defaultValue = "1") long current,
                                           @RequestParam(defaultValue = "20") long size) {
        return Result.ok(notificationService.page(access.currentPersonId(), unreadOnly, current, size));
    }

    @GetMapping("/unread-count")
    public Result<Long> unreadCount() {
        return Result.ok(notificationService.unreadCount(access.currentPersonId()));
    }

    @PutMapping("/{id}/read")
    public Result<Void> markRead(@PathVariable Long id) {
        notificationService.markRead(id, access.currentPersonId());
        return Result.ok();
    }

    @PutMapping("/read-all")
    public Result<Void> markAllRead() {
        notificationService.markAllRead(access.currentPersonId());
        return Result.ok();
    }
}
