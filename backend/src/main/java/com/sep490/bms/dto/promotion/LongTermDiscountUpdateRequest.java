package com.sep490.bms.dto.promotion;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

public record LongTermDiscountUpdateRequest(@NotNull @Min(0) Integer version,
        @NotNull Boolean active,@NotNull @Valid LongTermDiscountRequest settings) {}
