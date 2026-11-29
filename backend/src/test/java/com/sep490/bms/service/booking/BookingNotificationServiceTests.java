package com.sep490.bms.service.booking;

import static org.mockito.Mockito.*;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import com.sep490.bms.entity.account.*;
import com.sep490.bms.entity.location.Location;
import com.sep490.bms.repository.account.AccountRepository;
import com.sep490.bms.service.notification.NotificationService;

class BookingNotificationServiceTests {
    private final AccountRepository accounts=mock(AccountRepository.class);
    private final NotificationService notifications=mock(NotificationService.class);
    private final BookingNotificationService service=new BookingNotificationService(accounts,notifications);
    private final Location location=Location.builder().id(1L).ownerId(10L).name("Sân A").build();

    @Test void sendsOneNoticeToOwnerAndEachActiveStaffAtTheVenue() {
        when(accounts.findById(10L)).thenReturn(Optional.of(account(10L,Role.OWNER,AccountStatus.ACTIVE)));
        var staff=account(20L,Role.STAFF,AccountStatus.ACTIVE);
        when(accounts.findByRoleAndLocationId(Role.STAFF,1L)).thenReturn(List.of(staff,staff,
                account(21L,Role.STAFF,AccountStatus.LOCKED),account(22L,Role.STAFF,AccountStatus.DISABLED)));
        service.created(location,"PACKAGE",50L,"Gói #50 gồm 3 buổi");
        verify(notifications).notifyOnce(10L,"BOOKING_CREATED","Có lịch đặt sân mới",
                "Gói #50 gồm 3 buổi tại Sân A. Đang giữ chỗ, chờ thanh toán.","PACKAGE",50L);
        verify(notifications).notifyOnce(20L,"BOOKING_CREATED","Có lịch đặt sân mới",
                "Gói #50 gồm 3 buổi tại Sân A. Đang giữ chỗ, chờ thanh toán.","PACKAGE",50L);
        verifyNoMoreInteractions(notifications);
    }

    @Test void skipsInactiveOwnerAndDoesNotQueryOtherVenues() {
        when(accounts.findById(10L)).thenReturn(Optional.of(account(10L,Role.OWNER,AccountStatus.LOCKED)));
        when(accounts.findByRoleAndLocationId(Role.STAFF,1L)).thenReturn(List.of());
        service.created(location,"BOOKING",99L,"BK99");
        verifyNoInteractions(notifications);
        verify(accounts).findById(10L);
        verify(accounts).findByRoleAndLocationId(Role.STAFF,1L);
        verifyNoMoreInteractions(accounts);
    }

    private Account account(Long id,Role role,AccountStatus status) {
        return Account.builder().id(id).role(role).status(status).locationId(1L).build();
    }
}
