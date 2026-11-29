package com.sep490.bms.service.promotion;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.validation.annotation.Validated;
import com.sep490.bms.dto.promotion.*;
import com.sep490.bms.entity.account.Role;
import com.sep490.bms.entity.enums.*;
import com.sep490.bms.entity.location.Location;
import com.sep490.bms.entity.promotion.Voucher;
import com.sep490.bms.exception.AppException;
import com.sep490.bms.repository.promotion.VoucherRepository;
import com.sep490.bms.security.*;
import jakarta.persistence.*;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

/** Ưu đãi giảm ngay trên một gói, không phát voucher cho lần đặt tiếp theo. */
@Service @Validated @RequiredArgsConstructor @Transactional(readOnly=true)
public class LongTermDiscountService {
    private final VoucherRepository vouchers;
    private final LocationAccessService scope;
    private final EntityManager em;

    private Location ownerLocation(UserPrincipal user,boolean lock) {
        if(user==null || user.getRole()!=Role.OWNER) throw new AppException("Chỉ chủ sân được cấu hình",HttpStatus.FORBIDDEN);
        var location=scope.selectedLocation(user);
        if(lock) em.refresh(location,LockModeType.PESSIMISTIC_WRITE);
        if(!user.getId().equals(location.getOwnerId())) throw new AppException("Địa điểm không thuộc chủ sân",HttpStatus.FORBIDDEN);
        if(!"ACTIVE".equals(location.getStatus())) throw new AppException("Địa điểm không hoạt động");
        return location;
    }
    public List<LongTermDiscountResponse> list(UserPrincipal owner) {
        return configured(ownerLocation(owner,false).getId()).stream().map(LongTermDiscountResponse::from).toList();
    }
    private List<Voucher> configured(Long locationId) {
        return vouchers.findByLocationIdAndSourceOrderByMinOrderAmountAscIdAsc(locationId,VoucherSource.LONG_TERM);
    }
    private void configure(Voucher v,LongTermDiscountRequest request) {
        if(!request.isDiscountValid()) throw new AppException("Tiền giảm phải nhỏ hơn giá trị gói tối thiểu");
        if(configured(v.getLocationId()).stream().anyMatch(other -> !other.getId().equals(v.getId())
                && other.getMinOrderAmount().compareTo(request.minPackageAmount())==0))
            throw new AppException("Mốc giá trị gói đã tồn tại",HttpStatus.CONFLICT);
        v.setName(request.name().trim()); v.setMinOrderAmount(request.minPackageAmount()); v.setDiscountValue(request.discountAmount());
    }
    @Transactional
    public LongTermDiscountResponse create(UserPrincipal owner,@Valid LongTermDiscountRequest request) {
        var location=ownerLocation(owner,true);
        var v=Voucher.builder().locationId(location.getId()).code("LT"+UUID.randomUUID().toString().replace("-","").substring(0,18))
                .source(VoucherSource.LONG_TERM).targetGroup(VoucherTargetGroup.ALL_PLAYERS).discountType(DiscountType.AMOUNT)
                .status(VoucherStatus.PUBLISHED).build();
        configure(v,request);
        return LongTermDiscountResponse.from(vouchers.saveAndFlush(v));
    }
    @Transactional
    // LONG_TERM dùng entity Voucher nhưng có source riêng, bật/tắt bằng PUBLISHED/STOPPED.
    // Kiểm cả location, source và version: không dùng API này để sửa nhầm campaign hay ghi đè bản mới.
    public LongTermDiscountResponse update(UserPrincipal owner,Long id,@Valid LongTermDiscountUpdateRequest request) {
        var location=ownerLocation(owner,true);
        var v=vouchers.lockById(id).orElseThrow(() -> new AppException("Không tìm thấy ưu đãi",HttpStatus.NOT_FOUND));
        em.refresh(v,LockModeType.PESSIMISTIC_WRITE);
        if(!location.getId().equals(v.getLocationId()) || v.getSource()!=VoucherSource.LONG_TERM)
            throw new AppException("Ưu đãi không thuộc địa điểm",HttpStatus.FORBIDDEN);
        if(v.getVersion()!=request.version()) throw new AppException("Ưu đãi đã thay đổi; vui lòng tải lại",HttpStatus.CONFLICT);
        configure(v,request.settings()); v.setStatus(request.active() ? VoucherStatus.PUBLISHED : VoucherStatus.STOPPED);
        return LongTermDiscountResponse.from(vouchers.saveAndFlush(v));
    }
}
