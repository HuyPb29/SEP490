package com.sep490.bms.dto.promotion;

import java.math.BigDecimal;
import jakarta.validation.constraints.*;

/** Bổ sung trần cho campaign phần trăm cũ, không thay điều kiện đã phát hành khác. */
public record VoucherMaxDiscountRequest(@NotNull @Min(0) Integer version,
        @NotNull @DecimalMin("1") @Digits(integer=12, fraction=0) BigDecimal maxDiscountAmount) {}
