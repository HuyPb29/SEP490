package com.sep490.bms.dto.promotion;

import java.math.BigDecimal;
import jakarta.validation.constraints.*;

/** Mốc giá trị của một gói, không phải chi tiêu tích lũy của người chơi. */
public record LongTermDiscountRequest(@NotBlank @Size(max=100) String name,
        @NotNull @DecimalMin("2") @Digits(integer=12,fraction=0) BigDecimal minPackageAmount,
        @NotNull @DecimalMin("1") @Digits(integer=12,fraction=0) BigDecimal discountAmount) {
    @AssertTrue(message="Tiền giảm phải nhỏ hơn giá trị gói tối thiểu")
    public boolean isDiscountValid() {
        return minPackageAmount==null || discountAmount==null || discountAmount.compareTo(minPackageAmount)<0;
    }
}
