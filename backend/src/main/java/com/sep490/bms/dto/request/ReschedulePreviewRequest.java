package com.sep490.bms.dto.request;

import java.time.LocalDate;

import jakarta.validation.constraints.*;

/**
 * Nhận sân, ngày và khung giờ đích để kiểm tra hoặc tạo yêu cầu đổi lịch.
 */
// record là DTO bất biến: accessor là courtId()/date(), không phải getCourtId().
// Annotation kiểm từng trường, isValidSlot kiểm liên hệ start/end; kiểm sân thuộc location còn nằm ở service.
// endMinute=1440 biểu diễn hết ngày; khoảng thời gian dùng [startMinute, endMinute), slot tăng 30 phút.
public record ReschedulePreviewRequest(@NotNull @Positive Long courtId, @NotNull LocalDate date,
        @Min(0) @Max(1410) int startMinute, @Min(30) @Max(1440) int endMinute) {
    @AssertTrue(message="Slot phải theo bước 30 phút và giờ kết thúc sau giờ bắt đầu")
    public boolean isValidSlot() { return startMinute % 30 == 0 && endMinute % 30 == 0 && endMinute > startMinute; }
}
