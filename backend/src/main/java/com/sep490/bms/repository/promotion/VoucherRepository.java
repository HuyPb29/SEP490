package com.sep490.bms.repository.promotion;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import com.sep490.bms.entity.promotion.Voucher;

/**
 * Tra cứu voucher theo địa điểm, mã hoặc trạng thái và khóa voucher khi đổi hạn mức.
 */
@Repository
public interface VoucherRepository extends JpaRepository<Voucher, Long>, org.springframework.data.jpa.repository.JpaSpecificationExecutor<Voucher> {
    // Khóa voucher trước khi cập nhật usedCount/budgetUsed để hai đơn không cùng dùng lượt cuối/ngân sách cuối.
    // Kiểm bằng truy vấn đọc thường trước rồi mới save không đủ bảo vệ khi có request đồng thời.
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("select v from Voucher v where v.id = :id")
    java.util.Optional<Voucher> lockById(@org.springframework.data.repository.query.Param("id") Long id);
    java.util.Optional<Voucher> findByLocationIdAndCode(Long locationId, String code);
    @org.springframework.data.jpa.repository.Query("select v.id from Voucher v where v.locationId = :locationId and v.code = :code")
    java.util.Optional<Long> findIdByLocationAndCode(@org.springframework.data.repository.query.Param("locationId") Long locationId,
            @org.springframework.data.repository.query.Param("code") String code);
    boolean existsByLocationIdAndCode(Long locationId, String code);
    java.util.Optional<Voucher> findByLocationIdAndSourceAndTargetGroup(Long locationId,
            com.sep490.bms.entity.enums.VoucherSource source,
            com.sep490.bms.entity.enums.VoucherTargetGroup targetGroup);
    java.util.List<Voucher> findByLocationIdAndSourceOrderByMinOrderAmountAscIdAsc(Long locationId,
            com.sep490.bms.entity.enums.VoucherSource source);
}
