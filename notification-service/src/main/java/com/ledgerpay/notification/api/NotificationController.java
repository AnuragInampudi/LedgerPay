package com.ledgerpay.notification.api;

import java.util.UUID;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.ledgerpay.common.api.PageResponse;
import com.ledgerpay.notification.service.NotificationRecorder;
import com.ledgerpay.notification.service.NotificationRecorder.NotificationView;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

/** Read-only view of the notification history. Recipients are shown masked. */
@RestController
@Tag(name = "Notifications")
@SecurityRequirement(name = "bearer-jwt")
@Validated
public class NotificationController {

    private final NotificationRecorder recorder;

    public NotificationController(NotificationRecorder recorder) {
        this.recorder = recorder;
    }

    /** The caller's own notifications: the user ID comes from the JWT, so nobody can ask for someone else's. */
    @GetMapping("/api/v1/notifications")
    @Operation(summary = "Notifications sent to the logged-in user, newest first")
    public PageResponse<NotificationView> mine(@RequestParam(defaultValue = "0") @Min(0) int page,
                                               @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
                                               Authentication authentication) {
        return recorder.historyOf(UUID.fromString(authentication.getName()), page, size);
    }

    @GetMapping("/api/v1/admin/notifications/failed")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Notifications that could not be delivered (their events are in a dead-letter queue)")
    public PageResponse<NotificationView> failed(@RequestParam(defaultValue = "0") @Min(0) int page,
                                                 @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return recorder.failed(page, size);
    }
}
