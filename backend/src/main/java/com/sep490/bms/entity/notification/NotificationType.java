package com.sep490.bms.entity.notification;

/**
 * Feature: UC37 - Automated tasks and notifications
 * Các loại thông báo do job tự động sinh ra. Cột notification.type là VARCHAR(40) nên
 * mọi hằng số ở đây phải ngắn hơn 40 ký tự.
 */
public final class NotificationType {

    /** Đơn giữ chỗ HOLDING quá hold_expires_at nên bị huỷ tự động. */
    public static final String BOOKING_HOLD_EXPIRED = "BOOKING_HOLD_EXPIRED";
    public static final String BOOKING_ENDING_SOON = "BOOKING_ENDING_SOON";
    public static final String BOOKING_CREATED = "BOOKING_CREATED";

    /** Kỳ hạn dịch vụ của địa điểm đã hết, địa điểm bị khoá. */
    public static final String SERVICE_TERM_EXPIRED = "SERVICE_TERM_EXPIRED";

    /** Voucher đã quá valid_to, không nên tiếp tục phát cho khách. */
    public static final String VOUCHER_EXPIRED = "VOUCHER_EXPIRED";

    /** Khiếu nại chờ Owner quá 3 giờ trong giờ mở cửa (P33, MSG111). */
    public static final String COMPLAINT_OVERDUE = "COMPLAINT_OVERDUE";

    /** Giao dịch chờ xác nhận quá 15 phút đã chuyển cho chủ sân xử lý (D174, MSG118 cho Staff, MSG119 cho Owner). */
    public static final String PAYMENT_TRANSFERRED_TO_OWNER = "PAYMENT_TRANSFERRED_TO_OWNER";

    private NotificationType() {
    }
}
