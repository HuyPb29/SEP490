package com.sep490.bms.dto.promotion;

import java.math.BigDecimal;
import jakarta.validation.constraints.*;

/** Bổ sung hạn mức còn thiếu của chiến dịch cũ, không đổi giá trị giảm hay lịch hiệu lực. */
public record VoucherCampaignLimitsRequest(@NotNull @Min(0) Integer version,
        @NotNull @Min(1) Integer maxUsesPerPlayer,@NotNull @Min(1) Integer maxTotalUses,
        @NotNull @DecimalMin("1") @Digits(integer=12,fraction=0) BigDecimal budget) {}
