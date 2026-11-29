package com.sep490.bms.service.promotion;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.data.domain.*;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.http.HttpStatus;
import com.sep490.bms.common.PageResponse;
import com.sep490.bms.exception.AppException;
import com.sep490.bms.dto.promotion.*;
import com.sep490.bms.dto.request.VoucherGrantRequest;
import com.sep490.bms.entity.account.AccountStatus;
import com.sep490.bms.entity.account.Role;
import com.sep490.bms.entity.location.Location;
import com.sep490.bms.entity.enums.*;
import com.sep490.bms.entity.promotion.*;
import com.sep490.bms.repository.account.AccountRepository;
import com.sep490.bms.repository.location.LocationRepository;
import com.sep490.bms.repository.promotion.*;
import com.sep490.bms.security.*;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.validation.Valid;
import org.springframework.validation.annotation.Validated;
import lombok.RequiredArgsConstructor;

/**
 * Quản lý vòng đời voucher, kiểm tra điều kiện áp dụng và ghi nhận hoặc trả lại lượt dùng.
 */
@Service @Validated @RequiredArgsConstructor
@Transactional(readOnly=true)
public class VoucherService {
    private final VoucherRepository vouchers;
    private final VoucherGrantRepository grants;
    private final VoucherUsageRepository usages;
    private final AccountRepository accounts;
    private final LocationRepository locations;
    private final LocationAccessService scope;
    private final EntityManager em;

    private Pageable page(int page, int size) {
        if (page < 0 || size < 1 || size > 100) throw new AppException("Phân trang không hợp lệ");
        return PageRequest.of(page,size,Sort.by(Sort.Direction.DESC,"id"));
    }
    private void role(UserPrincipal user, Role role) {
        if (user == null || user.getRole() != role) throw new AppException("Không có quyền thực hiện",HttpStatus.FORBIDDEN);
    }
    private Long ownerLocation(UserPrincipal user) {
        role(user,Role.OWNER);
        Location l=scope.selectedLocation(user);
        activeLocation(l.getId());
        return l.getId();
    }
    private void activeLocation(Long id) {
        if (locations.findById(id).filter(l -> "ACTIVE".equals(l.getStatus())).isEmpty())
            throw new AppException("Địa điểm không hoạt động",HttpStatus.NOT_FOUND);
    }
    private Long ownerLocationForUpdate(UserPrincipal user) {
        role(user,Role.OWNER);
        Location location=scope.selectedLocationForUpdate(user);
        activeLocation(location.getId());
        return location.getId();
    }
    private Voucher locked(Long id) {
        return vouchers.lockById(id).orElseThrow(() -> new AppException("Không tìm thấy voucher",HttpStatus.NOT_FOUND));
    }
    private Voucher owned(UserPrincipal user, Long id) {
        Long location=ownerLocation(user);
        Voucher v=locked(id);
        if (!location.equals(v.getLocationId())) throw new AppException("Voucher không thuộc địa điểm đã chọn",HttpStatus.FORBIDDEN);
        return v;
    }
    public PageResponse<VoucherResponse> publicList(Long location, int page, int size) {
        activeLocation(location);
        LocalDate today=LocalDate.now();
        return PageResponse.from(vouchers.findAll((r,q,c) -> c.and(
                c.equal(r.get("locationId"),location), c.equal(r.get("status"),VoucherStatus.PUBLISHED),
                c.notEqual(r.get("source"),VoucherSource.LONG_TERM),
                c.notEqual(r.get("targetGroup"),VoucherTargetGroup.SPECIFIED),
                c.or(c.isNull(r.get("validFrom")),c.lessThanOrEqualTo(r.get("validFrom"),today)),
                c.or(c.isNull(r.get("validTo")),c.greaterThanOrEqualTo(r.get("validTo"),today)),
                c.or(c.isNull(r.get("maxTotalUses")),c.lessThan(r.get("usedCount"),r.get("maxTotalUses"))),
                c.or(c.isNull(r.get("budget")),c.lessThan(r.get("budgetUsed"),r.get("budget")))) ,page(page,size)).map(VoucherResponse::from));
    }
    public PageResponse<VoucherResponse> ownerList(UserPrincipal user, VoucherStatus status,int page,int size) {
        return list(ownerLocation(user),status,page,size);
    }
    public PageResponse<VoucherRecipientResponse> recipients(UserPrincipal user, String query, int page, int size) {
        ownerLocation(user);
        Pageable pageable = page(page, size);
        String term = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        if (term.length() < 2 || term.length() > 100) throw new AppException("Nhập từ 2 đến 100 ký tự để tìm người chơi");
        return PageResponse.from(accounts.findAll((root, q, cb) -> cb.and(
                cb.equal(root.get("role"), Role.PLAYER), cb.equal(root.get("status"), AccountStatus.ACTIVE),
                cb.or(cb.greaterThan(cb.locate(cb.lower(root.get("username")), term), 0),
                        cb.equal(cb.lower(root.get("email")), term), cb.equal(root.get("phone"), term))), pageable)
                .map(a -> new VoucherRecipientResponse(a.getId(), a.getUsername(), a.getFullName())));
    }

    public PageResponse<VoucherGrantRecipientResponse> grantRecipients(UserPrincipal user, Long id, int page, int size) {
        Long location = ownerLocation(user);
        Voucher voucher = vouchers.findById(id).orElseThrow(() -> new AppException("Không tìm thấy voucher", HttpStatus.NOT_FOUND));
        if (!location.equals(voucher.getLocationId())) throw new AppException("Voucher không thuộc địa điểm đã chọn", HttpStatus.FORBIDDEN);
        var result = grants.findByVoucherId(id, page(page, size));
        var players = accounts.findAllById(result.map(VoucherGrant::getPlayerId).toSet()).stream()
                .collect(java.util.stream.Collectors.toMap(com.sep490.bms.entity.account.Account::getId, a -> a));
        return PageResponse.from(result.map(g -> {
            var player = players.get(g.getPlayerId());
            return new VoucherGrantRecipientResponse(g.getId(), g.getPlayerId(), player == null ? null : player.getUsername(),
                    player == null ? null : player.getFullName(), g.getStatus(), g.getGrantedAt(), g.getExpiresAt());
        }));
    }
    private PageResponse<VoucherResponse> list(Long location,VoucherStatus status,int page,int size) {
        Specification<Voucher> spec=(r,q,c) -> c.and(c.equal(r.get("locationId"),location),c.notEqual(r.get("source"),VoucherSource.LONG_TERM),
                status==null ? c.conjunction():c.equal(r.get("status"),status));
        return PageResponse.from(vouchers.findAll(spec,page(page,size)).map(VoucherResponse::from));
    }
    public PageResponse<PersonalVoucherResponse> personalList(UserPrincipal user,int page,int size) {
        role(user,Role.PLAYER);
        return PageResponse.from(grants.findByPlayerId(user.getId(),page(page,size)).map(g -> new PersonalVoucherResponse(
                g.getId(),g.getStatus(),g.getGrantedAt(),g.getExpiresAt(),VoucherResponse.from(vouchers.findById(g.getVoucherId()).orElseThrow()))));
    }
    @Transactional
    public VoucherResponse create(UserPrincipal user,@Valid VoucherWriteRequest request) {
        Voucher v=Voucher.builder().locationId(ownerLocationForUpdate(user)).source(VoucherSource.CAMPAIGN).build();
        configure(v,request); return VoucherResponse.from(vouchers.saveAndFlush(v));
    }
    @Transactional
    public VoucherResponse update(UserPrincipal user,Long id,@Valid VoucherUpdateRequest request) {
        // Thống nhất Location -> Voucher với luồng đặt sân và serialize cấu hình người mới.
        ownerLocationForUpdate(user);
        Voucher v=owned(user,id);
        // F2/UC37: voucher đã hết hạn vẫn phải sửa được ngày để gia hạn, nếu không sẽ thành
        // bản ghi không thể cứu: DRAFT mới được sửa, mà publish() lại chặn ngày đã qua.
        boolean editable=v.getTargetGroup()==VoucherTargetGroup.NEW_PLAYERS && v.getStatus()!=VoucherStatus.DISABLED
                || v.getStatus()==VoucherStatus.DRAFT || v.getStatus()==VoucherStatus.EXPIRED
                || v.getStatus()==VoucherStatus.PUBLISHED && v.getTargetGroup()!=VoucherTargetGroup.NEW_PLAYERS
                && v.getValidTo()!=null && v.getValidTo().isBefore(LocalDate.now());
        if(!editable || v.getSource()!=VoucherSource.CAMPAIGN)
            throw new AppException("Chỉ sửa được ưu đãi người mới, voucher nháp hoặc đã hết hiệu lực",HttpStatus.CONFLICT);
        if(v.getVersion()!=request.version()) throw new AppException("Voucher đã thay đổi; tải lại dữ liệu",HttpStatus.CONFLICT);
        if((v.getTargetGroup()==VoucherTargetGroup.NEW_PLAYERS) != (request.voucher().targetGroup()==VoucherTargetGroup.NEW_PLAYERS))
            throw new AppException("Không đổi giữa ưu đãi người mới và voucher sự kiện; hãy sửa đúng loại voucher",HttpStatus.CONFLICT);
        configure(v,request.voucher());
        // configure() đã bắt validTo >= hôm nay, nên gia hạn xong là dùng lại được ngay.
        if(v.getStatus()==VoucherStatus.EXPIRED) v.setStatus(VoucherStatus.PUBLISHED);
        return VoucherResponse.from(vouchers.saveAndFlush(v));
    }
    private void configure(Voucher v,VoucherWriteRequest r) {
        if(r.targetGroup()==VoucherTargetGroup.NEW_PLAYERS) {
            var existing=vouchers.findByLocationIdAndSourceAndTargetGroup(v.getLocationId(),VoucherSource.CAMPAIGN,VoucherTargetGroup.NEW_PLAYERS);
            if(existing.isPresent() && !Objects.equals(existing.get().getId(),v.getId()))
                throw new AppException("Địa điểm đã có ưu đãi người mới. Hãy sửa voucher hiện có.",HttpStatus.CONFLICT);
        }
        requireRecordedLimits(v,r.maxTotalUses(),r.budget());
        requireBudget(r.discountType(), r.discountValue(), r.budget());
        requireMaxDiscount(r.discountType(), r.maxDiscountAmount());
        if(!r.isNewPlayerPolicyValid()) throw new AppException("Ưu đãi người mới chỉ dùng một lần và không cấu hình thời hạn, tổng lượt hoặc ngân sách");
        if(r.targetGroup()!=VoucherTargetGroup.NEW_PLAYERS && r.validTo()==null) throw new AppException("Thiếu ngày hiệu lực voucher");
        if(r.targetGroup()!=VoucherTargetGroup.NEW_PLAYERS && r.validTo().isBefore(LocalDate.now())) throw new AppException("Voucher đã hết hạn");
        String code=r.code()==null ? null:r.code().toUpperCase(Locale.ROOT);
        if(code!=null && !code.equalsIgnoreCase(v.getCode()) && vouchers.existsByLocationIdAndCode(v.getLocationId(),code))
            throw new AppException("Mã voucher đã tồn tại tại địa điểm",HttpStatus.CONFLICT);
        v.setCode(code); v.setName(r.name().trim()); v.setTargetGroup(r.targetGroup()); v.setDiscountType(r.discountType());
        v.setDiscountValue(r.discountValue()); v.setMinOrderAmount(r.minOrderAmount()); v.setValidFrom(r.validFrom());
        v.setMaxDiscountAmount(r.discountType()==DiscountType.PERCENT ? r.maxDiscountAmount() : null);
        v.setValidTo(r.validTo()); v.setGrantValidDays(r.grantValidDays()); v.setMaxUsesPerPlayer(r.maxUsesPerPlayer());
        v.setMaxTotalUses(r.maxTotalUses()); v.setBudget(r.budget());
        v.setAllowPoints(true); v.setMaxPointPercent(50); // P12/P13 fixed for every venue.
    }
    @Transactional
    public VoucherResponse publish(UserPrincipal user,Long id) {
        Voucher v=owned(user,id);
        requireBudget(v.getDiscountType(), v.getDiscountValue(), v.getBudget());
        requireMaxDiscount(v.getDiscountType(), v.getMaxDiscountAmount());
        if (v.getStatus() == VoucherStatus.DISABLED || v.getStatus() == VoucherStatus.STOPPED && v.getTargetGroup()!=VoucherTargetGroup.NEW_PLAYERS
                || v.getSource() != VoucherSource.CAMPAIGN)
            throw new AppException("Voucher không thể phát hành", HttpStatus.CONFLICT);
        requireCampaignLimits(v);
        if(v.getTargetGroup()!=VoucherTargetGroup.NEW_PLAYERS && (v.getValidFrom()==null || v.getValidTo()==null || v.getValidTo().isBefore(LocalDate.now())))
            throw new AppException("Ngày hiệu lực voucher không hợp lệ");
        v.setStatus(VoucherStatus.PUBLISHED); return VoucherResponse.from(vouchers.saveAndFlush(v));
    }
    @Transactional
    public VoucherResponse setMaxDiscount(UserPrincipal user,Long id,@Valid VoucherMaxDiscountRequest request) {
        Voucher v=owned(user,id);
        if(v.getSource()!=VoucherSource.CAMPAIGN || v.getDiscountType()!=DiscountType.PERCENT
                || !List.of(VoucherStatus.PUBLISHED,VoucherStatus.STOPPED).contains(v.getStatus())
                || v.getMaxDiscountAmount()!=null)
            throw new AppException("Chỉ bổ sung trần cho voucher phần trăm đã phát hành hoặc đã dừng chưa có trần",HttpStatus.CONFLICT);
        if(v.getVersion()!=request.version()) throw new AppException("Voucher đã thay đổi; tải lại dữ liệu",HttpStatus.CONFLICT);
        requireMaxDiscount(v.getDiscountType(), request.maxDiscountAmount());
        v.setMaxDiscountAmount(request.maxDiscountAmount());
        return VoucherResponse.from(vouchers.saveAndFlush(v));
    }
    @Transactional
    public VoucherResponse completeCampaignLimits(UserPrincipal user,Long id,@Valid VoucherCampaignLimitsRequest request) {
        Voucher v=owned(user,id);
        if(v.getSource()!=VoucherSource.CAMPAIGN || v.getTargetGroup()==VoucherTargetGroup.NEW_PLAYERS
                || !List.of(VoucherStatus.PUBLISHED,VoucherStatus.STOPPED).contains(v.getStatus()) || !missingCampaignLimits(v))
            throw new AppException("Chỉ bổ sung hạn mức còn thiếu của voucher sự kiện đã phát hành hoặc đã dừng",HttpStatus.CONFLICT);
        if(v.getVersion()!=request.version()) throw new AppException("Voucher đã thay đổi; tải lại dữ liệu",HttpStatus.CONFLICT);
        if(v.getMaxUsesPerPlayer()!=null && !v.getMaxUsesPerPlayer().equals(request.maxUsesPerPlayer())
                || v.getMaxTotalUses()!=null && !v.getMaxTotalUses().equals(request.maxTotalUses())
                || v.getBudget()!=null && v.getBudget().compareTo(request.budget())!=0)
            throw new AppException("Chỉ bổ sung hạn mức còn thiếu; giữ nguyên hạn mức đã cấu hình",HttpStatus.CONFLICT);
        requireRecordedLimits(v,request.maxTotalUses(),request.budget());
        requireBudget(v.getDiscountType(),v.getDiscountValue(),request.budget());
        v.setMaxUsesPerPlayer(request.maxUsesPerPlayer());v.setMaxTotalUses(request.maxTotalUses());v.setBudget(request.budget());
        return VoucherResponse.from(vouchers.saveAndFlush(v));
    }
    private boolean missingCampaignLimits(Voucher v) {
        return v.getMaxUsesPerPlayer()==null || v.getMaxTotalUses()==null || v.getBudget()==null;
    }
    private void requireCampaignLimits(Voucher v) {
        if(v.getSource()==VoucherSource.CAMPAIGN && v.getTargetGroup()!=VoucherTargetGroup.NEW_PLAYERS && missingCampaignLimits(v))
            throw new AppException("Voucher sự kiện thiếu hạn mức. Chủ sân cần bổ sung lượt dùng và ngân sách trước khi áp dụng.");
    }
    private void requireRecordedLimits(Voucher v,Integer total,BigDecimal budget) {
        if(total!=null && total<v.getUsedCount()) throw new AppException("Tổng lượt không được thấp hơn số lượt đã dùng",HttpStatus.BAD_REQUEST,
                Map.of("maxTotalUses","Tổng lượt phải từ "+v.getUsedCount()+" trở lên"));
        if(budget!=null && budget.compareTo(v.getBudgetUsed())<0) throw new AppException("Ngân sách không được thấp hơn số tiền đã dùng",HttpStatus.BAD_REQUEST,
                Map.of("budget","Ngân sách phải từ "+v.getBudgetUsed().toPlainString()+" đồng trở lên"));
    }
    private void requireMaxDiscount(DiscountType type, BigDecimal cap) {
        if(type==DiscountType.PERCENT && (cap==null || cap.signum()<=0))
            throw new AppException("Voucher phần trăm chưa có mức giảm tối đa mỗi đơn. Chủ sân cần bổ sung trước khi áp dụng.",
                    HttpStatus.BAD_REQUEST,Map.of("maxDiscountAmount","Nhập mức giảm tối đa mỗi đơn lớn hơn 0"));
    }
    private void requireBudget(DiscountType type, BigDecimal discount, BigDecimal budget) {
        if (type == DiscountType.AMOUNT && budget != null && discount != null && budget.compareTo(discount) < 0)
            throw new AppException("Ngân sách phải lớn hơn hoặc bằng số tiền giảm của một voucher", HttpStatus.BAD_REQUEST,
                    java.util.Map.of("budget", "Ngân sách phải lớn hơn hoặc bằng số tiền giảm của một voucher"));
    }
    @Transactional
    public VoucherResponse stop(UserPrincipal user, Long id) {
        Voucher v = owned(user, id);
        if (v.getStatus() == VoucherStatus.STOPPED) return VoucherResponse.from(v);
        if (v.getStatus() != VoucherStatus.PUBLISHED)
            throw new AppException("Chỉ dừng được voucher đã phát hành", HttpStatus.CONFLICT);
        v.setStatus(VoucherStatus.STOPPED);
        v.setDisabledBy(user.getId());
        return VoucherResponse.from(vouchers.saveAndFlush(v));
    }
    @Transactional
    public List<PersonalVoucherResponse> grant(UserPrincipal user,Long id,@Valid VoucherGrantRequest request) {
        Voucher v=owned(user,id);
        if(v.getStatus()!=VoucherStatus.PUBLISHED || v.getTargetGroup()!=VoucherTargetGroup.SPECIFIED || v.getSource()!=VoucherSource.CAMPAIGN)
            throw new AppException("Chỉ cấp campaign SPECIFIED đã publish",HttpStatus.CONFLICT);
        requireCampaignLimits(v);
        if(v.getValidTo()!=null && v.getValidTo().isBefore(LocalDate.now())) throw new AppException("Voucher hết hạn");
        Set<Long> ids=new LinkedHashSet<>(request.playerIds());
        if(ids.size()>100) throw new AppException("Tối đa100 Player mỗi yêu cầu");
        for(Long player:ids) if(accounts.findById(player).filter(a -> a.getRole()==Role.PLAYER && a.getStatus()==AccountStatus.ACTIVE).isEmpty())
            throw new AppException("Player không tồn tại hoặc không hoạt động");
        LocalDateTime now=LocalDateTime.now();
        LocalDateTime expiry=v.getValidTo()==null ? null:v.getValidTo().plusDays(1).atStartOfDay();
        if(v.getGrantValidDays()!=null) {
            LocalDateTime relative=now.plusDays(v.getGrantValidDays());
            if(expiry==null || relative.isBefore(expiry)) expiry=relative;
        }
        List<PersonalVoucherResponse> result=new ArrayList<>();
        for(Long player:ids) {
            VoucherGrant g=grants.saveAndFlush(VoucherGrant.builder().voucherId(id).playerId(player).expiresAt(expiry).build());
            result.add(new PersonalVoucherResponse(g.getId(),g.getStatus(),g.getGrantedAt(),g.getExpiresAt(),VoucherResponse.from(v)));
        }
        return result;
    }
    // Check chỉ báo giá, chưa trừ lượt/ngân sách và chưa đánh dấu grant USED.
    // Khi tạo đơn, consume phải kiểm lại vì người khác có thể dùng hết voucher sau lần check này.
    public VoucherCheckResponse check(UserPrincipal user,@Valid VoucherCheckRequest request) {
        role(user,Role.PLAYER);
        Voucher v=resolve(request.locationId(),request.selection(),false);
        if(v.getSource()==VoucherSource.LONG_TERM) throw new AppException("Ưu đãi dài hạn chỉ được tự động áp dụng trên gói nhiều buổi");
        return evaluate(v,user.getId(),request.locationId(),request.orderAmount(),request.selection());
    }
    /** Chỉ PackageService chọn nội bộ, không đưa mã này vào danh sách voucher nhập tay. */
    // Ưu đãi LONG_TERM giảm ngay theo giá trị một gói; khác voucher LOYALTY thưởng cho lần đặt sau.
    // Chọn mức tiền giảm lớn nhất trong các mốc đủ điều kiện; PackageService so tiếp với voucher đã chọn.
    public Optional<Voucher> bestLongTermDiscount(Long locationId,BigDecimal amount) {
        return vouchers.findByLocationIdAndSourceOrderByMinOrderAmountAscIdAsc(locationId,VoucherSource.LONG_TERM).stream()
                .filter(v -> v.getStatus()==VoucherStatus.PUBLISHED && v.getDiscountType()==DiscountType.AMOUNT
                        && v.getMinOrderAmount().compareTo(amount)<=0 && v.getDiscountValue().signum()>0
                        && v.getDiscountValue().compareTo(amount)<0)
                .max(Comparator.comparing(Voucher::getDiscountValue).thenComparing(Voucher::getMinOrderAmount)
                        .thenComparing(Voucher::getId,Comparator.reverseOrder()));
    }
    private Voucher resolve(Long location,VoucherSelection selection,boolean lock) {
        Long id;
        if(selection.grantId()!=null) id=grants.findById(selection.grantId()).orElseThrow(() -> new AppException("Voucher không khả dụng")).getVoucherId();
        else id=vouchers.findIdByLocationAndCode(location,selection.code().trim().toUpperCase(Locale.ROOT))
                .orElseThrow(() -> new AppException("Voucher không khả dụng"));
        if(!lock) return vouchers.findById(id).orElseThrow();
        Voucher v=locked(id);
        // resolve may have loaded this entity before waiting for another transaction.
        em.refresh(v,LockModeType.PESSIMISTIC_WRITE);
        if(selection.grantId()!=null) em.refresh(grants.findById(selection.grantId()).orElseThrow());
        return v;
    }
    /**
     * F6/UC24 — Bộ kiểm tra chung: địa điểm/trạng thái → thời hạn → đối tượng → đơn tối thiểu → lượt/ngân sách.
     * Voucher công khai chọn bằng code; voucher cá nhân phải có grantId đúng Player và còn AVAILABLE.
     * STOPPED vẫn cho dùng grant cá nhân đã cấp; DISABLED không qua được nhánh ngoại lệ này.
     * Tính bằng BigDecimal, phần trăm làm tròn xuống và chặn theo maxDiscountAmount; tiền còn lại phải > 0.
     */
    private VoucherCheckResponse evaluate(Voucher v,Long player,Long location,BigDecimal amount,VoucherSelection selection) {
        activeLocation(location);
        boolean stoppedPersonalVoucher = v.getStatus() == VoucherStatus.STOPPED
                && v.getTargetGroup() == VoucherTargetGroup.SPECIFIED && selection.grantId() != null;
        if (!location.equals(v.getLocationId()) || (v.getStatus() != VoucherStatus.PUBLISHED && !stoppedPersonalVoucher))
            throw new AppException("Voucher không khả dụng");
        requireCampaignLimits(v);
        LocalDateTime now=LocalDateTime.now();
        if(v.getValidFrom()!=null && now.toLocalDate().isBefore(v.getValidFrom()) || v.getValidTo()!=null && now.toLocalDate().isAfter(v.getValidTo()))
            throw new AppException("Voucher ngoài thời hạn sử dụng");
        if(v.getTargetGroup()==VoucherTargetGroup.SPECIFIED) {
            VoucherGrant g=selection.grantId()==null ? null:grants.findById(selection.grantId()).orElse(null);
            if(g==null || !g.getVoucherId().equals(v.getId()) || !g.getPlayerId().equals(player) || g.getStatus()!=VoucherGrantStatus.AVAILABLE
                    || g.getExpiresAt()!=null && !g.getExpiresAt().isAfter(now)) throw new AppException("Voucher cá nhân không khả dụng");
        } else if(selection.grantId()!=null) throw new AppException("Voucher công khai phải chọn bằng code");
        if(v.getTargetGroup()==VoucherTargetGroup.NEW_PLAYERS && em.createQuery(
                "select count(b) from Booking b where b.playerId=:p and b.locationId=:l and exists (select pay.id from Payment pay where pay.status=com.sep490.bms.entity.enums.PaymentStatus.CONFIRMED and (pay.bookingId=b.id or pay.packageId=b.packageId))",Long.class)
                .setParameter("p",player).setParameter("l",location)
                .getSingleResult()>0)
            throw new AppException("Voucher chỉ dành cho Player mới tại địa điểm");
        if(v.getTargetGroup()==VoucherTargetGroup.NEW_PLAYERS && usages.countNewPlayerUsesAtLocation(player,location)>0)
            throw new AppException("Bạn đã dùng hoặc đang giữ ưu đãi người mới tại địa điểm này");
        if(amount.compareTo(v.getMinOrderAmount())<0) throw new AppException("Chưa đạt giá trị đơn tối thiểu");
        if(v.getMaxTotalUses()!=null && v.getUsedCount()>=v.getMaxTotalUses()) throw new AppException("Voucher hết lượt");
        if(v.getMaxUsesPerPlayer()!=null && usages.countByVoucherIdAndPlayerIdAndStatus(v.getId(),player,VoucherUsageStatus.USED)>=v.getMaxUsesPerPlayer())
            throw new AppException("Đã hết lượt sử dụng cá nhân");
        BigDecimal discount=v.getDiscountType()==DiscountType.AMOUNT ? v.getDiscountValue()
                :amount.multiply(v.getDiscountValue()).divide(BigDecimal.valueOf(100),0,RoundingMode.DOWN);
        requireMaxDiscount(v.getDiscountType(),v.getMaxDiscountAmount());
        if(v.getDiscountType()==DiscountType.PERCENT) discount=discount.min(v.getMaxDiscountAmount());
        if (discount.compareTo(amount) >= 0) {
            throw new AppException("Voucher không thể làm số tiền phải trả bằng 0 (FR78, BR15)");
        }
        if(discount.signum()<=0) throw new AppException("Giá trị giảm không hợp lệ");
        if(v.getBudget()!=null && v.getBudgetUsed().add(discount).compareTo(v.getBudget())>0) throw new AppException("Voucher không đủ ngân sách");
        return new VoucherCheckResponse(v.getId(),selection.grantId(),amount,discount,amount.subtract(discount));
    }

    /** F3 must call inside booking-creation transaction, after saving the booking. Never expose as an HTTP mutation. */
    @Transactional(propagation=Propagation.MANDATORY)
    // MANDATORY yêu cầu transaction từ workflow tạo booking; không tách commit voucher khỏi commit đặt sân.
    // Khóa voucher rồi kiểm lịch sử usage: gọi lặp cùng lựa chọn trả kết quả cũ, không tăng usedCount lần nữa.
    // Thứ tự bắt buộc: voucher trước, điểm sau; lưu discount vào booking để giữ snapshot giá đã chốt.
    public VoucherUsage consumeForBooking(Long bookingId,@Valid VoucherSelection selection) {
        var b=em.find(com.sep490.bms.entity.booking.Booking.class,bookingId,LockModeType.PESSIMISTIC_WRITE);
        if(b==null) throw new AppException("Không tìm thấy booking",HttpStatus.NOT_FOUND);
        if(b.getPlayerId()==null || b.getBookingType()==BookingType.WALK_IN || b.getPackageId()!=null || b.getStatus()!=BookingStatus.HOLDING
                || b.getHoldExpiresAt()!=null && !b.getHoldExpiresAt().isAfter(LocalDateTime.now())) throw new AppException("Booking không thể dùng voucher");
        Voucher v=resolve(b.getLocationId(),selection,true);
        if(v.getSource()==VoucherSource.LONG_TERM) throw new AppException("Ưu đãi dài hạn không áp dụng cho đặt sân lẻ");
        Optional<VoucherUsage> existing=usages.findByBookingId(bookingId);
        if(existing.isPresent()) {
            VoucherUsage u=existing.get();
            if(u.getStatus()!=VoucherUsageStatus.USED || !u.getVoucherId().equals(v.getId()) || !Objects.equals(u.getVoucherGrantId(),selection.grantId()))
                throw new AppException("Booking đã có lịch sử voucher",HttpStatus.CONFLICT);
            return u;
        }
        lockNewPlayerClaim(v,b.getPlayerId());
        VoucherCheckResponse quote=evaluate(v,b.getPlayerId(),b.getLocationId(),b.getListAmount(),selection);
        if(b.getPointsUsed()>0) throw new AppException("Phải áp voucher trước điểm (BR41)");
        if(quote.discountAmount().add(b.getPointDiscount()).compareTo(b.getListAmount())>=0) throw new AppException("Tổng giảm phải nhỏ hơn giá trị đơn");
        v.setUsedCount(v.getUsedCount()+1); v.setBudgetUsed(v.getBudgetUsed().add(quote.discountAmount()));
        if(selection.grantId()!=null) grants.findById(selection.grantId()).orElseThrow().setStatus(VoucherGrantStatus.USED);
        b.setVoucherDiscount(quote.discountAmount()); b.setFinalAmount(quote.amountAfterVoucher().subtract(b.getPointDiscount()));
        return usages.saveAndFlush(VoucherUsage.builder().voucherId(v.getId()).voucherGrantId(selection.grantId()).playerId(b.getPlayerId())
                .bookingId(bookingId).discountAmount(quote.discountAmount()).build());
    }
    /** Tiêu voucher trong transaction tạo gói; rollback tạo gói tự hoàn tác lượt và ngân sách đã tiêu. */
    @Transactional(propagation=Propagation.MANDATORY)
    // Gói có một VoucherUsage ở cấp package, không tiêu voucher riêng cho từng buổi con.
    // LONG_TERM chỉ áp dụng cho gói nhiều buổi, còn DAY là đơn trong một ngày.
    public VoucherUsage consumeForPackage(Long packageId,@Valid VoucherSelection selection) {
        var pkg=em.find(com.sep490.bms.entity.booking.BookingPackage.class,packageId,LockModeType.PESSIMISTIC_WRITE);
        if(pkg==null || pkg.getStatus()!=BookingStatus.HOLDING || pkg.getHoldExpiresAt()==null || !pkg.getHoldExpiresAt().isAfter(LocalDateTime.now()))
            throw new AppException("Gói không còn giữ chỗ");
        Voucher voucher=resolve(pkg.getLocationId(),selection,true);
        if(voucher.getSource()==VoucherSource.LONG_TERM && pkg.getPackageType()==PackageType.DAY)
            throw new AppException("Ưu đãi dài hạn không áp dụng cho đơn một ngày");
        var old=usages.findByPackageId(packageId);
        if(old.isPresent()) {
            VoucherUsage usage=old.get();
            if(usage.getStatus()!=VoucherUsageStatus.USED || !usage.getVoucherId().equals(voucher.getId()) || !Objects.equals(usage.getVoucherGrantId(),selection.grantId()))
                throw new AppException("Gói đã có voucher",HttpStatus.CONFLICT);
            return usage;
        }
        if(pkg.getPointsUsed()>0) throw new AppException("Áp voucher trước điểm");
        lockNewPlayerClaim(voucher,pkg.getPlayerId());
        var quote=evaluate(voucher,pkg.getPlayerId(),pkg.getLocationId(),pkg.getListAmount(),selection);
        voucher.setUsedCount(voucher.getUsedCount()+1);voucher.setBudgetUsed(voucher.getBudgetUsed().add(quote.discountAmount()));
        if(selection.grantId()!=null) grants.findById(selection.grantId()).orElseThrow().setStatus(VoucherGrantStatus.USED);
        pkg.setVoucherDiscount(quote.discountAmount());pkg.setFinalAmount(quote.amountAfterVoucher());
        return usages.saveAndFlush(VoucherUsage.builder().voucherId(voucher.getId()).voucherGrantId(selection.grantId())
                .playerId(pkg.getPlayerId()).packageId(packageId).discountAmount(quote.discountAmount()).build());
    }
    private void lockNewPlayerClaim(Voucher voucher,Long playerId) {
        // F3 already locks venue then player before creating rows; keep the same player lock for internal callers.
        if(voucher.getTargetGroup()==VoucherTargetGroup.NEW_PLAYERS)
            accounts.findByIdForUpdate(playerId).orElseThrow(() -> new AppException("Không tìm thấy tài khoản",HttpStatus.NOT_FOUND));
    }
    @Transactional(propagation=Propagation.MANDATORY)
    public void restoreForFailedPackage(Long packageId) {
        var pkg=em.find(com.sep490.bms.entity.booking.BookingPackage.class,packageId,LockModeType.PESSIMISTIC_WRITE);
        if(pkg==null || !List.of(BookingStatus.EXPIRED,BookingStatus.PAYMENT_REJECTED,BookingStatus.CANCELLED_BY_FACILITY)
                .contains(pkg.getStatus())) throw new AppException("Gói chưa thất bại");
        usages.findByPackageId(packageId).ifPresent(this::restoreUsage);
    }
    @Transactional(propagation=Propagation.MANDATORY)
    public void restoreForFailedBooking(Long bookingId) {
        var b=em.find(com.sep490.bms.entity.booking.Booking.class,bookingId,LockModeType.PESSIMISTIC_WRITE);
        if(b==null) throw new AppException("Không tìm thấy booking",HttpStatus.NOT_FOUND);
        if(!List.of(BookingStatus.EXPIRED,BookingStatus.PAYMENT_REJECTED,BookingStatus.CANCELLED_BY_FACILITY).contains(b.getStatus()))
            throw new AppException("Booking chưa ở trạng thái thất bại được hoàn voucher");
        // BR14: a package has exactly one voucher usage. BR45 returns that usage once
        // for an eligible court-cancelled session; never invent fractional voucher uses.
        var found=b.getPackageId()==null?usages.findByBookingId(bookingId):usages.findByPackageId(b.getPackageId());
        if(found.isEmpty()) return;
        restoreUsage(found.get());
    }
    // Trả lượt phải đọc lại usage dưới khóa: hai buổi trong cùng gói có thể cùng gọi hoàn voucher.
    // RETURNED là dấu chống hoàn hai lần; giảm bộ đếm/ngân sách và mở lại grant trong cùng transaction.
    // Grant trở lại AVAILABLE vẫn phải qua kiểm ngày hết hạn khi dùng lần tới, không tự gia hạn.
    private void restoreUsage(VoucherUsage u) {
        Voucher v=locked(u.getVoucherId());em.refresh(v,LockModeType.PESSIMISTIC_WRITE);
        em.refresh(u,LockModeType.PESSIMISTIC_WRITE); // A different session may already have returned this package usage.
        if(u.getStatus()==VoucherUsageStatus.RETURNED) return;
        if(v.getUsedCount()<1 || v.getBudgetUsed().compareTo(u.getDiscountAmount())<0) throw new AppException("Dữ liệu lượt voucher không nhất quán",HttpStatus.CONFLICT);
        v.setUsedCount(v.getUsedCount()-1); v.setBudgetUsed(v.getBudgetUsed().subtract(u.getDiscountAmount()));
        if(u.getVoucherGrantId()!=null) grants.findById(u.getVoucherGrantId()).orElseThrow().setStatus(VoucherGrantStatus.AVAILABLE);
        u.setStatus(VoucherUsageStatus.RETURNED); u.setReturnedAt(LocalDateTime.now());
    }

    /**
     * UC15 #9, BR47, BR48: tặng voucher của chương trình theo lô cho Player khi thanh toán gói được xác nhận.
     * Chỉ tặng được voucher Player được chỉ định (SPECIFIED) đã phát hành, còn hạn; hạn của lượt tặng tính như grant().
     * F3 gọi trong giao dịch xác nhận thanh toán gói.
     *
     * @return false nếu voucher không tặng được (bị tắt, hết hạn, không phải loại được chỉ định)
     */
    @Transactional(propagation=Propagation.MANDATORY)
    public boolean grantForBatchOffer(Long voucherId,Long playerId,String note) {
        Voucher v=locked(voucherId);
        em.refresh(v, LockModeType.PESSIMISTIC_WRITE);
        LocalDateTime now=LocalDateTime.now();
        if(v.getStatus()!=VoucherStatus.PUBLISHED || v.getTargetGroup()!=VoucherTargetGroup.SPECIFIED
                || v.getValidTo()!=null && v.getValidTo().isBefore(now.toLocalDate())) return false;
        LocalDateTime expiry=v.getValidTo()==null ? null:v.getValidTo().plusDays(1).atStartOfDay();
        if(v.getGrantValidDays()!=null) {
            LocalDateTime relative=now.plusDays(v.getGrantValidDays());
            if(expiry==null || relative.isBefore(expiry)) expiry=relative;
        }
        grants.saveAndFlush(VoucherGrant.builder().voucherId(voucherId).playerId(playerId).expiresAt(expiry).note(note).build());
        return true;
    }

}
