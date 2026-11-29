package com.sep490.bms.service.booking;

import java.util.LinkedHashSet;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.sep490.bms.entity.account.AccountStatus;
import com.sep490.bms.entity.account.Role;
import com.sep490.bms.entity.location.Location;
import com.sep490.bms.entity.notification.NotificationType;
import com.sep490.bms.repository.account.AccountRepository;
import com.sep490.bms.service.notification.NotificationService;

import lombok.RequiredArgsConstructor;

/** Thông báo cùng transaction đặt sân; rollback thì không lưu hoặc phát thông báo. */
@Service
@RequiredArgsConstructor
public class BookingNotificationService {
    private final AccountRepository accounts;
    private final NotificationService notifications;

    @Transactional(propagation = Propagation.MANDATORY)
    public void created(Location location, String refType, Long refId, String details) {
        var recipients = new LinkedHashSet<Long>();
        if (location.getOwnerId() != null) {
            accounts.findById(location.getOwnerId())
                    .filter(account -> account.getRole() == Role.OWNER && account.getStatus() == AccountStatus.ACTIVE)
                    .ifPresent(account -> recipients.add(account.getId()));
        }
        accounts.findByRoleAndLocationId(Role.STAFF, location.getId()).stream()
                .filter(account -> account.getStatus() == AccountStatus.ACTIVE)
                .forEach(account -> recipients.add(account.getId()));
        for (Long recipient : recipients) {
            notifications.notifyOnce(recipient, NotificationType.BOOKING_CREATED, "Có lịch đặt sân mới",
                    details + " tại " + location.getName() + ". Đang giữ chỗ, chờ thanh toán.", refType, refId);
        }
    }
}
