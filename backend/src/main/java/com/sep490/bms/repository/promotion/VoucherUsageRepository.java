package com.sep490.bms.repository.promotion;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import com.sep490.bms.entity.promotion.VoucherUsage;

/**
 * Tra cứu lượt dùng voucher theo booking hoặc gói và đếm lượt đã dùng của Player.
 */
@Repository
public interface VoucherUsageRepository extends JpaRepository<VoucherUsage, Long> {
    long countByVoucherIdAndPlayerIdAndStatus(Long voucherId, Long playerId, com.sep490.bms.entity.enums.VoucherUsageStatus status);
    java.util.Optional<VoucherUsage> findByBookingId(Long bookingId);
    java.util.Optional<VoucherUsage> findByPackageId(Long packageId);
    @org.springframework.data.jpa.repository.Query("select count(u) from VoucherUsage u join Voucher v on v.id=u.voucherId "
            + "where u.playerId=:playerId and v.locationId=:locationId "
            + "and v.targetGroup=com.sep490.bms.entity.enums.VoucherTargetGroup.NEW_PLAYERS "
            + "and u.status=com.sep490.bms.entity.enums.VoucherUsageStatus.USED")
    long countNewPlayerUsesAtLocation(@org.springframework.data.repository.query.Param("playerId") Long playerId,
            @org.springframework.data.repository.query.Param("locationId") Long locationId);
}
