package com.sep490.bms.controller.reschedule;

import com.sep490.bms.common.ApiResponse;
import com.sep490.bms.dto.request.ReschedulePreviewRequest;
import com.sep490.bms.entity.reschedule.RescheduleRequest;
import com.sep490.bms.security.UserPrincipal;
import com.sep490.bms.service.reschedule.RescheduleService;
import jakarta.validation.Valid;
import java.time.LocalDateTime;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/**
 * Cho Player xem trước chênh lệch giá, tạo và tra cứu yêu cầu đổi lịch.
 */
// @PreAuthorize chặn role sai ở cửa controller; service tiếp tục kiểm booking có thuộc Player này không.
// POST preview trả Quote; POST create mới tạo RescheduleRequest. Cùng payload slot nhưng tác dụng khác nhau.
@RestController
@RequiredArgsConstructor
@PreAuthorize("hasRole('PLAYER')")
public class RescheduleRequestController {
    private final RescheduleService service;
    @GetMapping("/api/bookings/{id}/reschedule-deadline")
    public ApiResponse<LocalDateTime> deadline(@AuthenticationPrincipal UserPrincipal user, @PathVariable Long id) {
        return ApiResponse.success(service.playerDeadline(user, id));
    }

    @PostMapping("/api/bookings/{id}/reschedule-requests/preview")
    public ApiResponse<RescheduleService.Quote> preview(@AuthenticationPrincipal UserPrincipal u,@PathVariable Long id,@Valid @RequestBody ReschedulePreviewRequest r) {
        return ApiResponse.success(service.preview(u,id,r));
    }
    @PostMapping("/api/bookings/{id}/reschedule-requests")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<RescheduleRequest> create(@AuthenticationPrincipal UserPrincipal u,@PathVariable Long id,@Valid @RequestBody ReschedulePreviewRequest r) {
        return ApiResponse.success(service.create(u,id,r));
    }
    @GetMapping("/api/bookings/{id}/reschedule-requests")
    public ApiResponse<List<RescheduleRequest>> list(@AuthenticationPrincipal UserPrincipal u,@PathVariable Long id) {
        return ApiResponse.success(service.requests(u,id));
    }
    @GetMapping("/api/reschedule-requests/{id}")
    public ApiResponse<RescheduleRequest> detail(@AuthenticationPrincipal UserPrincipal u,@PathVariable Long id) {
        return ApiResponse.success(service.detail(u,id));
    }
}
