package com.sep490.bms.dto.promotion;

import java.math.BigDecimal;
import java.time.LocalDate;
import com.sep490.bms.entity.enums.*;
import jakarta.validation.constraints.*;

/** Owner campaigns only. SPECIFIED uses grants instead of a public code. */
public record VoucherWriteRequest(
        @Size(max=20) @Pattern(regexp="[A-Za-z0-9_-]+") String code,
        @NotBlank @Size(max=100) String name,
        @NotNull VoucherTargetGroup targetGroup,
        @NotNull DiscountType discountType,
        @NotNull @DecimalMin("1") @Digits(integer=12, fraction=0) BigDecimal discountValue,
        @NotNull @DecimalMin("0") @Digits(integer=12, fraction=0) BigDecimal minOrderAmount,
        @NotNull LocalDate validFrom,
        @NotNull LocalDate validTo,
        @Min(1) @Max(3650) Integer grantValidDays,
        @NotNull @Min(1) Integer maxUsesPerPlayer,
        @NotNull @Min(1) Integer maxTotalUses,
        @NotNull @DecimalMin("1") @Digits(integer=12, fraction=0) BigDecimal budget,
        Boolean allowPoints, @Min(1) @Max(100) Integer maxPointPercent,
        @DecimalMin("1") @Digits(integer=12, fraction=0) BigDecimal maxDiscountAmount) {
    public VoucherWriteRequest(String code, String name, VoucherTargetGroup targetGroup, DiscountType discountType,
            BigDecimal discountValue, BigDecimal minOrderAmount, LocalDate validFrom, LocalDate validTo,
            Integer grantValidDays, Integer maxUsesPerPlayer, Integer maxTotalUses, BigDecimal budget) {
        this(code,name,targetGroup,discountType,discountValue,minOrderAmount,validFrom,validTo,grantValidDays,
                maxUsesPerPlayer,maxTotalUses,budget,true,50,null);
    }
    public VoucherWriteRequest(String code, String name, VoucherTargetGroup targetGroup, DiscountType discountType,
            BigDecimal discountValue, BigDecimal minOrderAmount, LocalDate validFrom, LocalDate validTo,
            Integer grantValidDays, Integer maxUsesPerPlayer, Integer maxTotalUses, BigDecimal budget,
            Boolean allowPoints, Integer maxPointPercent) {
        this(code,name,targetGroup,discountType,discountValue,minOrderAmount,validFrom,validTo,grantValidDays,
                maxUsesPerPlayer,maxTotalUses,budget,allowPoints,maxPointPercent,null);
    }
    @AssertTrue(message="Voucher phần trăm bắt buộc có mức giảm tối đa mỗi đơn")
    public boolean isMaxDiscountValid() { return discountType != DiscountType.PERCENT || maxDiscountAmount != null; }
    @AssertTrue(message="P12/P13: luôn kết hợp điểm, tỷ lệ cố định 50%")
    public boolean isPointPolicyValid() { return (allowPoints==null || allowPoints) && (maxPointPercent==null || maxPointPercent==50); }
    @AssertTrue(message="Ngày hết hạn phải từ ngày bắt đầu trở đi")
    public boolean isDateRangeValid() { return validFrom == null || validTo == null || !validTo.isBefore(validFrom); }
    @AssertTrue(message="SPECIFIED không có code; voucher công khai bắt buộc có code")
    public boolean isCodeValid() { return targetGroup == null || (targetGroup == VoucherTargetGroup.SPECIFIED ? code == null : code != null && !code.isBlank()); }
    @AssertTrue(message="Phần trăm giảm từ 1 đến 99")
    public boolean isPercentageValid() { return discountType != DiscountType.PERCENT || discountValue == null || discountValue.compareTo(BigDecimal.valueOf(99)) <= 0; }
    @AssertTrue(message="Ngân sách phải lớn hơn hoặc bằng số tiền giảm của một voucher")
    public boolean isBudgetValid() { return discountType != DiscountType.AMOUNT || budget == null || discountValue == null || budget.compareTo(discountValue) >= 0; }
}
