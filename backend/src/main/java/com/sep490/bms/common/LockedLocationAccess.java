package com.sep490.bms.common;

import java.time.LocalDateTime;
import org.springframework.http.HttpStatus;
import com.sep490.bms.entity.location.Location;
import com.sep490.bms.exception.AppException;

/** BR62/P29: quyền xuất dữ liệu và xin gia hạn trong 30 ngày sau khi khóa. */
public final class LockedLocationAccess {
    public static final int DAYS = 30;

    private LockedLocationAccess() {}

    public static LocalDateTime deadline(Location location) {
        return "ACTIVE".equals(location.getStatus()) || location.getLockedAt() == null
                ? null : location.getLockedAt().plusDays(DAYS);
    }

    public static boolean allowed(Location location, LocalDateTime now) {
        if ("ACTIVE".equals(location.getStatus())) return true;
        LocalDateTime deadline = deadline(location);
        return deadline != null && !now.isAfter(deadline);
    }

    public static void requireAllowed(Location location, LocalDateTime now) {
        if (allowed(location, now)) return;
        String message = deadline(location) == null
                ? "Chưa xác định thời điểm khóa địa điểm. Vui lòng liên hệ quản trị viên trước khi tải dữ liệu hoặc xin gia hạn."
                : "Đã quá " + DAYS + " ngày kể từ khi địa điểm bị khóa, không thể tải dữ liệu hoặc xin gia hạn.";
        throw new AppException(message, HttpStatus.FORBIDDEN);
    }
}
