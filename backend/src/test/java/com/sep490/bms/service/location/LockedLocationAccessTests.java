package com.sep490.bms.service.location;

import static org.assertj.core.api.Assertions.*;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import com.sep490.bms.common.LockedLocationAccess;
import com.sep490.bms.dto.location.LocationDetailDto;
import com.sep490.bms.entity.location.Location;
import com.sep490.bms.exception.AppException;

class LockedLocationAccessTests {
    private final LocalDateTime now = LocalDateTime.of(2026, 11, 29, 10, 0);

    @Test void activeVenueDoesNotUseOldLockDate() {
        var location = Location.builder().status("ACTIVE").lockedAt(now.minusYears(1)).build();
        assertThat(LockedLocationAccess.allowed(location, now)).isTrue();
        assertThat(LockedLocationAccess.deadline(location)).isNull();
    }

    @Test void lockedVenueWithinThirtyDaysCanExportAndRenew() {
        var location = Location.builder().status("LOCKED").lockedAt(now.minusDays(29)).build();
        assertThat(LockedLocationAccess.allowed(location, now)).isTrue();
        assertThat(LockedLocationAccess.deadline(location)).isEqualTo(now.plusDays(1));
    }

    @Test void exactlyThirtyDaysIsAllowedButOneNanosecondLaterIsNot() {
        var location = Location.builder().status("LOCKED").lockedAt(now.minusDays(30)).build();
        assertThat(LockedLocationAccess.allowed(location, now)).isTrue();
        assertThat(LockedLocationAccess.allowed(location, now.plusNanos(1))).isFalse();
        assertThatThrownBy(() -> LockedLocationAccess.requireAllowed(location, now.plusNanos(1)))
                .isInstanceOfSatisfying(AppException.class,
                        ex -> assertThat(ex.getStatus()).isEqualTo(HttpStatus.FORBIDDEN));
    }

    @Test void missingLockDateDoesNotGrantUnlimitedAccess() {
        var location = Location.builder().status("LOCKED").build();
        assertThat(LockedLocationAccess.allowed(location, now)).isFalse();
        assertThatThrownBy(() -> LockedLocationAccess.requireAllowed(location, now))
                .hasMessageContaining("Chưa xác định thời điểm khóa");
    }

    @Test void dtoExposesDeadlineAndPermissionForOwnerUi() {
        var lockedAt = LocalDateTime.now().minusDays(31);
        var location = Location.builder().status("LOCKED").lockedAt(lockedAt).build();
        var dto = LocationDetailDto.fromEntity(location, List.of(), null);
        assertThat(dto.isLockedAccessAllowed()).isFalse();
        assertThat(dto.getLockedAccessDeadline()).isEqualTo(lockedAt.plusDays(30));
        location.setStatus("ACTIVE");
        dto = LocationDetailDto.fromEntity(location, List.of(), null);
        assertThat(dto.isLockedAccessAllowed()).isTrue();
        assertThat(dto.getLockedAccessDeadline()).isNull();
    }
}
