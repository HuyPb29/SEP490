package com.sep490.bms.dto.promotion;

import java.math.BigDecimal;
import com.sep490.bms.entity.enums.VoucherStatus;
import com.sep490.bms.entity.promotion.Voucher;

public record LongTermDiscountResponse(Long id,String name,BigDecimal minPackageAmount,
        BigDecimal discountAmount,boolean active,int version) {
    public static LongTermDiscountResponse from(Voucher v) {
        return new LongTermDiscountResponse(v.getId(),v.getName(),v.getMinOrderAmount(),v.getDiscountValue(),
                v.getStatus()==VoucherStatus.PUBLISHED,v.getVersion());
    }
}
