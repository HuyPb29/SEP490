package com.sep490.bms.service.promotion;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import java.math.BigDecimal;
import java.time.*;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import com.sep490.bms.dto.promotion.*;
import com.sep490.bms.entity.account.Role;
import com.sep490.bms.entity.booking.BookingPackage;
import com.sep490.bms.entity.enums.*;
import com.sep490.bms.entity.location.Location;
import com.sep490.bms.entity.promotion.*;
import com.sep490.bms.exception.AppException;
import com.sep490.bms.repository.account.AccountRepository;
import com.sep490.bms.repository.location.LocationRepository;
import com.sep490.bms.repository.promotion.*;
import com.sep490.bms.security.*;
import jakarta.persistence.*;

@ExtendWith(MockitoExtension.class)
class VoucherMaxDiscountTests {
    @Mock VoucherRepository vouchers;
    @Mock VoucherGrantRepository grants;
    @Mock VoucherUsageRepository usages;
    @Mock AccountRepository accounts;
    @Mock LocationRepository locations;
    @Mock LocationAccessService scope;
    @Mock EntityManager em;
    @InjectMocks VoucherService service;

    Voucher voucher() {
        return Voucher.builder().id(10L).locationId(1L).code("CAP10").name("Giảm có trần")
                .source(VoucherSource.CAMPAIGN).targetGroup(VoucherTargetGroup.ALL_PLAYERS).status(VoucherStatus.PUBLISHED)
                .discountType(DiscountType.PERCENT).discountValue(BigDecimal.TEN).maxDiscountAmount(BigDecimal.valueOf(200000))
                .minOrderAmount(BigDecimal.ZERO).budget(BigDecimal.valueOf(1000000)).build();
    }
    VoucherCheckResponse check(Voucher v,String amount) {
        when(locations.findById(1L)).thenReturn(Optional.of(Location.builder().id(1L).status("ACTIVE").build()));
        when(vouchers.findIdByLocationAndCode(1L,"CAP10")).thenReturn(Optional.of(10L));
        when(vouchers.findById(10L)).thenReturn(Optional.of(v));
        return service.check(UserPrincipal.builder().id(2L).role(Role.PLAYER).build(),
                new VoucherCheckRequest(1L,new BigDecimal(amount),new VoucherSelection("CAP10",null)));
    }
    @ParameterizedTest @CsvSource({"999,99","1999999,199999","2000000,200000","2000010,200000","10000000,200000","50000000,200000"})
    void percentDiscountIsRoundedDownThenCapped(String amount,String expected) {
        var result=check(voucher(),amount);
        assertThat(result.discountAmount()).isEqualByComparingTo(expected);
        assertThat(result.amountAfterVoucher()).isEqualByComparingTo(new BigDecimal(amount).subtract(new BigDecimal(expected)));
        verify(usages,never()).saveAndFlush(any());
    }
    @Test void capIsAppliedBeforeRemainingBudgetCheck() {
        var v=voucher(); v.setBudget(BigDecimal.valueOf(200000));
        assertThat(check(v,"50000000").discountAmount()).isEqualByComparingTo("200000");
    }
    @Test void insufficientBudgetStillRejectsInsteadOfReducingDiscountAgain() {
        var v=voucher(); v.setBudget(BigDecimal.valueOf(199999));
        assertThatThrownBy(() -> check(v,"50000000")).isInstanceOf(AppException.class).hasMessageContaining("ngân sách");
    }
    @Test void legacyPercentWithoutCapIsNotApplied() {
        var v=voucher(); v.setMaxDiscountAmount(null);
        assertThatThrownBy(() -> check(v,"50000000")).isInstanceOf(AppException.class).hasMessageContaining("mức giảm tối đa");
    }
    @Test void amountVoucherRemainsUnchangedWithoutCap() {
        var v=voucher(); v.setDiscountType(DiscountType.AMOUNT); v.setDiscountValue(BigDecimal.valueOf(10000)); v.setMaxDiscountAmount(null);
        assertThat(check(v,"100000").discountAmount()).isEqualByComparingTo("10000");
    }
    @Test void packageConsumptionAndBudgetUseCappedAmount() {
        var v=voucher();
        var pkg=BookingPackage.builder().id(30L).playerId(2L).locationId(1L).status(BookingStatus.HOLDING)
                .holdExpiresAt(LocalDateTime.now().plusMinutes(10)).listAmount(BigDecimal.valueOf(50000000)).build();
        when(em.find(BookingPackage.class,30L,LockModeType.PESSIMISTIC_WRITE)).thenReturn(pkg);
        when(vouchers.findIdByLocationAndCode(1L,"CAP10")).thenReturn(Optional.of(10L));
        when(vouchers.lockById(10L)).thenReturn(Optional.of(v));
        when(locations.findById(1L)).thenReturn(Optional.of(Location.builder().id(1L).status("ACTIVE").build()));
        when(usages.saveAndFlush(any(VoucherUsage.class))).thenAnswer(invocation -> invocation.getArgument(0));
        var usage=service.consumeForPackage(30L,new VoucherSelection("CAP10",null));
        assertThat(usage.getDiscountAmount()).isEqualByComparingTo("200000");
        assertThat(pkg.getVoucherDiscount()).isEqualByComparingTo("200000");
        assertThat(pkg.getFinalAmount()).isEqualByComparingTo("49800000");
        assertThat(v.getBudgetUsed()).isEqualByComparingTo("200000"); assertThat(v.getUsedCount()).isEqualTo(1);
    }
}
