package com.sep490.bms.service.promotion;

import static org.assertj.core.api.Assertions.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import com.sep490.bms.dto.promotion.VoucherWriteRequest;
import com.sep490.bms.entity.enums.*;
import jakarta.validation.Validation;

class NewPlayerVoucherPolicyTests {
    VoucherWriteRequest request(VoucherTargetGroup target,LocalDate from,LocalDate to,Integer uses,BigDecimal budget,DiscountType type,BigDecimal cap) {
        return new VoucherWriteRequest("WELCOME","Chào người mới",target,type,BigDecimal.TEN,BigDecimal.ZERO,from,to,null,
                uses,null,budget,true,50,cap);
    }
    boolean valid(VoucherWriteRequest request) {
        try(var factory=Validation.buildDefaultValidatorFactory()) {return factory.getValidator().validate(request).isEmpty();}
    }
    @Test void newPlayerNeedsNoDatesOrCampaignBudget() {
        assertThat(valid(request(VoucherTargetGroup.NEW_PLAYERS,null,null,1,null,DiscountType.AMOUNT,null))).isTrue();
    }
    @Test void newPlayerCannotChooseMultipleUsesOrDatesOrBudget() {
        assertThat(valid(request(VoucherTargetGroup.NEW_PLAYERS,null,null,2,null,DiscountType.AMOUNT,null))).isFalse();
        assertThat(valid(request(VoucherTargetGroup.NEW_PLAYERS,LocalDate.now(),LocalDate.now().plusDays(1),1,null,DiscountType.AMOUNT,null))).isFalse();
        assertThat(valid(request(VoucherTargetGroup.NEW_PLAYERS,null,null,1,BigDecimal.valueOf(1000),DiscountType.AMOUNT,null))).isFalse();
    }
    @Test void percentWelcomeStillRequiresPositiveCap() {
        assertThat(valid(request(VoucherTargetGroup.NEW_PLAYERS,null,null,1,null,DiscountType.PERCENT,null))).isFalse();
        assertThat(valid(request(VoucherTargetGroup.NEW_PLAYERS,null,null,1,null,DiscountType.PERCENT,BigDecimal.valueOf(20000)))).isTrue();
    }
    @Test void eventsStillRequireDatesAndCampaignLimits() {
        assertThat(valid(request(VoucherTargetGroup.ALL_PLAYERS,null,null,1,null,DiscountType.AMOUNT,null))).isFalse();
    }
}
