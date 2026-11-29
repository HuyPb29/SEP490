package com.sep490.bms.service.reschedule;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import com.sep490.bms.dto.booking.RescheduleEligibility;
import com.sep490.bms.dto.request.*;
import com.sep490.bms.entity.account.Role;
import com.sep490.bms.entity.account.AccountStatus;
import com.sep490.bms.entity.location.Location;
import com.sep490.bms.entity.booking.*;
import com.sep490.bms.entity.enums.*;
import com.sep490.bms.entity.location.Court;
import com.sep490.bms.entity.notification.Notification;
import com.sep490.bms.entity.payment.*;
import com.sep490.bms.entity.reschedule.*;
import com.sep490.bms.exception.AppException;
import com.sep490.bms.repository.account.AccountRepository;
import com.sep490.bms.security.*;
import com.sep490.bms.service.booking.*;
import com.sep490.bms.service.integration.FileStorageService;
import com.sep490.bms.service.promotion.LoyaltyPointService;
import com.sep490.bms.service.team.MatchService;
import jakarta.persistence.*;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

/**
 * Tính chênh lệch, quản lý slot giữ khi đổi lịch và xử lý xác nhận phụ thu.
 */
@Service
@RequiredArgsConstructor
@Transactional
public class RescheduleService {
    private static final int MAX_CHANGES = 1;
    private final EntityManager em;
    private final BookingChangeSupport support;
    private final SlotAvailabilityService availability;
    private final PriceCalculator prices;
    private final LocationAccessService access;
    private final LoyaltyPointService points;
    private final FileStorageService storage;
    private final MatchService matches;
    private final AccountRepository accounts;
    private final com.sep490.bms.service.payment.PaymentTransferPolicy transferPolicy;
    // SRS parameter table P02/P03/P04/P05/P25: fixed values, no Owner settings.
    private final int cutoffHours=6;
    private final int cutoffPercent=50;
    private final int bufferMinutes=60;
    private final int holdMinutes=10; // D171: báo chuyển khoản phụ thu trong 10 phút.

    @jakarta.annotation.PostConstruct
    void validatePolicy() {
        if(cutoffHours<0 || cutoffPercent<0 || cutoffPercent>100 || bufferMinutes<0 || holdMinutes<1)
            throw new IllegalStateException("Invalid reschedule timing policy");
    }

    public record Quote(BigDecimal oldListAmount, BigDecimal newListAmount, BigDecimal amountPaid,
            BigDecimal extraAmount, LocalDateTime rescheduleDeadline, LocalDateTime approveDeadline, boolean free) {
        public boolean isNoDifferenceRefund() {
            return !free && newListAmount.compareTo(oldListAmount) < 0;
        }
    }
    public record Instructions(Long requestId, BigDecimal amountDue, LocalDateTime holdExpiresAt,
            LocalDateTime approveDeadline, String bankName, String bankAccountNo, String bankAccountHolder,
            String qrImageUrl, String transferContent) {}
    public record PaymentView(Payment payment, List<PaymentProof> proofs, String bookingCode,
            String customerName, String customerPhone, String courtName, LocalDate playDate,
            String startTime, String endTime, String transferContent) {}
    public record PaymentProgress(Long id, PaymentStatus status, LocalDateTime resubmitDeadline,
            String resubmitReason, int resubmitsLeft, BigDecimal receivedAmount, BigDecimal remainingAmount,
            String receiptNo, LocalDateTime confirmedAt, String rejectReason, LocalDateTime submittedAt) {}

    public List<Payment> staffPayments(UserPrincipal u,PaymentStatus status) {
        Long location=access.selectedLocation(u).getId();
        List<Payment> list=em.createQuery("select p from Payment p where p.locationId=:l and p.rescheduleRequestId is not null and p.status=:s order by p.submittedAt,p.id",Payment.class)
                .setParameter("l",location).setParameter("s",status==null?PaymentStatus.AWAITING_CONFIRMATION:status).getResultList();
        // FR120, BR58 (D182): đánh dấu giao dịch quá 15 phút (báo đỏ) và đã chuyển cho chủ sân (khóa nút của Staff).
        LocalDateTime now=LocalDateTime.now();
        list.forEach(p -> {
            p.setOverdue(transferPolicy.overdue(p, now));
            p.setTransferredToOwner(transferPolicy.transferredToOwner(p, now));
        });
        if (!list.isEmpty()) {
            Map<Long, String> codes = new HashMap<>();
            em.createQuery("select r.id, b.bookingCode from RescheduleRequest r, Booking b where r.bookingId=b.id and r.id in :ids", Object[].class)
                    .setParameter("ids", list.stream().map(Payment::getRescheduleRequestId).toList())
                    .getResultList().forEach(row -> codes.put((Long) row[0], (String) row[1]));
            list.forEach(p -> p.setBookingCode(codes.get(p.getRescheduleRequestId())));
        }
        return list;
    }
    public PaymentView payment(UserPrincipal u,Long id) {
        Payment p=em.find(Payment.class,id);
        if(p==null) throw new AppException("Không tìm thấy thanh toán",HttpStatus.NOT_FOUND);
        if(p.getRescheduleRequestId()==null) throw new AppException("Không tìm thấy thanh toán phụ thu đổi lịch",HttpStatus.NOT_FOUND);
        RescheduleRequest r=find(p.getRescheduleRequestId());Booking b=support.booking(r.getBookingId());
        if (u.getRole() == Role.PLAYER) {
            support.player(u, b);
        } else {
            if (!access.selectedLocation(u).getId().equals(b.getLocationId())) {
                throw new AppException("Sai địa điểm", HttpStatus.FORBIDDEN);
            }
            LocalDateTime now = LocalDateTime.now();
            p.setOverdue(transferPolicy.overdue(p, now));
            p.setTransferredToOwner(transferPolicy.transferredToOwner(p, now));
        }
        p.setBookingCode(b.getBookingCode());
        var customer = accounts.findById(b.getPlayerId()).orElse(null);
        Court court = em.find(Court.class, r.getNewCourtId());
        return new PaymentView(p, em.createQuery("select p from PaymentProof p where p.paymentId=:id order by p.id",PaymentProof.class).setParameter("id",id).getResultList(),
                b.getBookingCode(), customer == null ? null : customer.getFullName(), customer == null ? null : customer.getPhone(),
                court == null ? null : court.getName(), r.getNewDate(),
                com.sep490.bms.common.MinuteTime.format(r.getNewStartMinute()), com.sep490.bms.common.MinuteTime.format(r.getNewEndMinute()),
                b.getBookingCode() + " DL" + r.getId());
    }

    /**
     * F5/UC21 — Hạn đổi = giờ chơi - min(6 giờ, 50% khoảng từ lúc tạo booking tới giờ chơi).
     * Ví dụ tạo trước giờ chơi 4 giờ thì phải đổi trước 2 giờ; tạo trước 24 giờ thì cutoff là 6 giờ.
     * Đây là hạn tạo yêu cầu, khác holdExpiresAt (gửi chứng từ) và approveDeadline (duyệt phụ thu).
     */
    public LocalDateTime deadline(Booking b) {
        LocalDateTime start = support.start(b);
        long seconds = Math.max(0, Duration.between(b.getCreatedAt(), start).getSeconds());
        long cutoff = Math.min(cutoffHours * 3600L, seconds * cutoffPercent / 100);
        return start.minusSeconds(cutoff);
    }
    private boolean pending(RescheduleRequest r) {
        return r.getStatus() == RescheduleStatus.PENDING_PAYMENT || r.getStatus() == RescheduleStatus.AWAITING_CONFIRMATION;
    }
    // Tính điều kiện cho cả danh sách để FE hiện nút đúng, tránh một truy vấn riêng cho mỗi booking.
    // eligible cần: đã trả tiền, location ACTIVE, chưa bị ảnh hưởng/chờ đổi, còn lượt và chưa quá cutoff.
    // Đây là snapshot để hiển thị; create/quote vẫn kiểm lại dưới transaction khi người dùng bấm xác nhận.
    @Transactional(readOnly = true)
    public Map<Long, RescheduleEligibility> eligibility(Collection<Booking> bookings, LocalDateTime now) {
        List<Long> ids=bookings.stream()
                .filter(b -> b.getStatus()==BookingStatus.CONFIRMED && b.getBookingType()!=BookingType.WALK_IN)
                .map(Booking::getId).toList();
        if(ids.isEmpty()) return Map.of();

        Set<Long> paid=new HashSet<>(em.createQuery("""
                select b.id from Booking b where b.id in :ids
                    and exists (select l.id from Location l where l.id=b.locationId and l.status='ACTIVE')
                    and exists (select p.id from Payment p where p.status=:confirmed
                        and (p.bookingId=b.id or (b.packageId is not null and p.packageId=b.packageId)))
                """,Long.class).setParameter("ids",ids).setParameter("confirmed",PaymentStatus.CONFIRMED).getResultList());
        Set<Long> affected=new HashSet<>(em.createQuery("""
                select a.bookingId from AffectedBooking a where a.bookingId in :ids and a.status=:status
                """,Long.class).setParameter("ids",ids).setParameter("status",AffectedStatus.PENDING).getResultList());
        Map<Long,Long> open=new HashMap<>();
        em.createQuery("""
                select r from RescheduleRequest r where r.bookingId in :ids
                    and (r.approveDeadline is null or r.approveDeadline > :now)
                    and (r.status=:awaiting or (r.status=:unpaid and (r.holdExpiresAt is null or r.holdExpiresAt > :now)))
                order by r.id desc
                """,RescheduleRequest.class).setParameter("ids",ids).setParameter("now",now)
                .setParameter("awaiting",RescheduleStatus.AWAITING_CONFIRMATION)
                .setParameter("unpaid",RescheduleStatus.PENDING_PAYMENT).getResultList()
                .forEach(request -> open.putIfAbsent(request.getBookingId(),request.getId()));

        Map<Long,RescheduleEligibility> result=new HashMap<>();
        for(Booking b:bookings) {
            if(b.getStatus()!=BookingStatus.CONFIRMED || b.getBookingType()==BookingType.WALK_IN) continue;
            Long id=b.getId();
            LocalDateTime deadline=deadline(b);
            Long pendingRequestId=open.get(id);
            boolean eligible=paid.contains(id) && !affected.contains(id) && pendingRequestId==null
                    && now.isBefore(deadline) && b.getRescheduleCount()<MAX_CHANGES;
            result.put(id,new RescheduleEligibility(eligible,deadline,pendingRequestId));
        }
        return result;
    }
    public List<RescheduleRequest> requests(UserPrincipal u, Long bookingId) {
        Booking b = support.booking(bookingId); support.player(u, b);
        List<RescheduleRequest> result = all(b);
        if (!result.isEmpty()) {
            Map<Long, String> names = new HashMap<>();
            em.createQuery("select c from Court c where c.id in :ids", Court.class)
                    .setParameter("ids", result.stream().map(RescheduleRequest::getNewCourtId).toList())
                    .getResultList().forEach(c -> names.put(c.getId(), c.getName()));
            result.forEach(r -> r.setNewCourtName(names.get(r.getNewCourtId())));
        }
        return result;
    }
    public RescheduleRequest detail(UserPrincipal u, Long id) {
        RescheduleRequest r = find(id); Booking b = support.booking(r.getBookingId()); support.player(u,b);
        return r;
    }
    private RescheduleRequest find(Long id) {
        RescheduleRequest r = em.find(RescheduleRequest.class, id);
        if (r == null) throw new AppException("Không tìm thấy yêu cầu đổi lịch", HttpStatus.NOT_FOUND);
        return r;
    }
    private List<RescheduleRequest> all(Booking b) {
        return em.createQuery("select r from RescheduleRequest r where r.bookingId=:id order by r.id desc", RescheduleRequest.class)
                .setParameter("id",b.getId()).getResultList();
    }
    public LocalDateTime playerDeadline(UserPrincipal user, Long bookingId) {
        Booking booking = support.booking(bookingId);
        support.player(user, booking);
        return deadline(booking);
    }

    // Preview không tạo yêu cầu/slot đích; expireFor có thể kết thúc yêu cầu cũ đã hết hạn.
    // Vì có bước dọn expiry, không được hiểu POST preview này là tuyệt đối không ghi DB.
    public Quote preview(UserPrincipal u, Long id, ReschedulePreviewRequest slot) {
        Booking b = support.booking(id); support.player(u,b); expireFor(b);
        return quote(b,slot,false);
    }
    public RescheduleRequest create(UserPrincipal u, Long id, ReschedulePreviewRequest slot) {
        Booking b = support.booking(id); support.player(u,b); expireFor(b);
        return createFor(b,slot,false);
    }
    /** Facility choice already holds the booking lock and bypasses only the paid-reschedule cutoff/count. */
    public RescheduleRequest createFree(Booking b, ReschedulePreviewRequest slot) {
        return createFor(b,slot,true);
    }
    private static AppException changeError(String code,String reason,String message,HttpStatus status) {
        return new AppException(message + " (" + code + ")",status,Map.of("code",code,"reason",reason));
    }

    private static AppException blocked(String reason,String message,HttpStatus status) {
        return changeError("MSG62",reason,"Không đổi lịch được: " + message,status);
    }

    /**
     * Dùng chung cho xem giá và tạo yêu cầu để cùng một bộ quy tắc kiểm lịch, giá, hạn và quyền đổi.
     * free chỉ bỏ cutoff/số lượt đổi trả phí; vẫn cần booking đã xác nhận/đã trả tiền và slot hợp lệ.
     * Tham số bookingId truyền vào availability cho phép phần lịch mới giao với chính slot cũ của booking.
     */
    private Quote quote(Booking b, ReschedulePreviewRequest slot, boolean free) {
        support.confirmed(b); support.paid(b);
        if (b.getBookingType() == BookingType.WALK_IN) throw new AppException("Booking tại quầy không đổi lịch online");
        if (!free && b.getRescheduleCount() >= MAX_CHANGES)
            throw blocked("LIMIT_REACHED","đã hết lượt đổi lịch.",HttpStatus.CONFLICT);
        if (!free && !LocalDateTime.now().isBefore(deadline(b)))
            throw blocked("DEADLINE_PASSED","đã quá hạn đổi lịch.",HttpStatus.CONFLICT);
        if (all(b).stream().anyMatch(this::pending))
            throw blocked("REQUEST_PENDING","đang có yêu cầu đổi lịch.",HttpStatus.CONFLICT);
        if (!free && !em.createQuery("select a from AffectedBooking a where a.bookingId=:id and a.status=:s", AffectedBooking.class)
                .setParameter("id", b.getId()).setParameter("s", AffectedStatus.PENDING).getResultList().isEmpty())
            throw new AppException("Hãy chọn xử lý booking bị ảnh hưởng", HttpStatus.CONFLICT);
        if (slot == null || slot.courtId() == null || slot.date() == null || !slot.isValidSlot()
                || slot.startMinute()<0 || slot.endMinute()>1440) throw new AppException("Slot không hợp lệ");
        if (free && slot.endMinute() - slot.startMinute() > b.getEndMinute() - b.getStartMinute())
            throw blocked("DURATION_EXCEEDED", "đổi miễn phí chỉ áp dụng cho khung bằng hoặc ngắn hơn lịch gốc.", HttpStatus.BAD_REQUEST);
        Court c = support.lock(Court.class,slot.courtId());
        Location l = em.find(Location.class,b.getLocationId());
        if (!c.getLocationId().equals(b.getLocationId()) || !c.isActive() || !"ACTIVE".equals(l.getStatus()))
            throw new AppException("Sân phải hoạt động và thuộc cùng địa điểm");
        LocalDateTime newStart = slot.date().atStartOfDay().plusMinutes(slot.startMinute());
        if (!newStart.isAfter(LocalDateTime.now()))
            throw blocked("SLOT_IN_PAST","slot mới phải ở tương lai.",HttpStatus.BAD_REQUEST);
        BookingPackage pkg = b.getPackageId()==null ? null : em.find(BookingPackage.class,b.getPackageId());
        // BR31: buổi trong gói đổi trong thời hạn gói; booking lẻ và booking của đơn đặt lẻ (BR64) theo BR02.
        if (pkg!=null && pkg.getPackageType()!=PackageType.DAY) {
            if (slot.date().isBefore(pkg.getStartDate()) || slot.date().isAfter(pkg.getEndDate()))
                throw blocked("OUTSIDE_PACKAGE","slot mới nằm ngoài thời hạn gói.",HttpStatus.BAD_REQUEST);
        } else if (slot.date().isAfter(LocalDate.now().plusDays(l.getAdvanceBookingDays())))
            throw blocked("ADVANCE_LIMIT","slot mới vượt hạn đặt trước.",HttpStatus.BAD_REQUEST);
        var problem=availability.findProblem(l.getId(),c.getId(),slot.date(),slot.startMinute(),slot.endMinute(),b.getId());
        if(problem.isPresent()) {
            throw switch(problem.get()) {
                case TAKEN -> changeError("MSG28","SLOT_TAKEN","Slot vừa có người giữ hoặc đặt. Vui lòng chọn slot khác.",HttpStatus.CONFLICT);
                case CLOSED -> changeError("MSG31","SLOT_CLOSED","Slot mới ngoài giờ mở cửa.",HttpStatus.CONFLICT);
                case MAINTENANCE -> changeError("MSG31","SLOT_MAINTENANCE","Slot mới đang bảo trì.",HttpStatus.CONFLICT);
            };
        }
        BigDecimal newPrice = prices.totalPrice(c.getId(),slot.date(),slot.startMinute(),slot.endMinute());
        // Phụ thu chỉ là max(giá mới - giá niêm yết gốc, 0); đổi sang lịch rẻ hơn không hoàn phần chênh.
        // Nhánh free luôn có phụ thu 0; không lấy số tiền client gửi lên để quyết định khoản phải trả.
        BigDecimal extra = free ? BigDecimal.ZERO : newPrice.subtract(b.getListAmount()).max(BigDecimal.ZERO);
        LocalDateTime approve = (newStart.isBefore(support.start(b)) ? newStart : support.start(b)).minusMinutes(bufferMinutes);
        if (extra.signum()>0 && !approve.isAfter(LocalDateTime.now()))
            throw blocked("APPROVAL_DEADLINE","không còn thời gian xác nhận phụ thu.",HttpStatus.CONFLICT);
        return new Quote(b.getListAmount(),newPrice,support.paidAmount(b),extra,deadline(b),approve,free);
    }
    // Tạo request và các BookingSlot đích cùng transaction; mỗi slot là 30 phút, endMinute là cận không lấy.
    // Giữ slot mới tối đa 10 phút và không vượt hạn duyệt; lịch cũ tiếp tục tồn tại khi chờ phụ thu.
    // Phần giao với lịch cũ tạo inactive để tránh hai dòng active vi phạm unique index của cùng ô sân.
    private RescheduleRequest createFor(Booking b, ReschedulePreviewRequest slot, boolean free) {
        Quote q=quote(b,slot,free);
        LocalDateTime hold=LocalDateTime.now().plusMinutes(holdMinutes);
        if(hold.isAfter(q.approveDeadline())) hold=q.approveDeadline();
        RescheduleRequest r=RescheduleRequest.builder().bookingId(b.getId()).newCourtId(slot.courtId()).newDate(slot.date())
                .newStartMinute(slot.startMinute()).newEndMinute(slot.endMinute()).oldListAmount(q.oldListAmount())
                .newListAmount(q.newListAmount()).extraAmount(q.extraAmount()).free(free)
                .status(RescheduleStatus.PENDING_PAYMENT).holdExpiresAt(hold).approveDeadline(q.approveDeadline()).build();
        em.persist(r); em.flush();
        Map<Integer,BigDecimal> slotPrices=prices.slotPrices(List.of(slot.courtId()),slot.date()).get(slot.courtId());
        Set<Integer> originalStarts = new HashSet<>(em.createQuery("""
                select s.slotStartMinute from BookingSlot s
                where s.bookingId=:booking and s.courtId=:court and s.slotDate=:date and s.active=true
                """, Integer.class).setParameter("booking", b.getId()).setParameter("court", slot.courtId())
                .setParameter("date", slot.date()).getResultList());
        // Phần giao nhau vẫn do lịch cũ giữ cho tới khi yêu cầu được duyệt.
        for(int m=slot.startMinute();m<slot.endMinute();m+=30)
            em.persist(BookingSlot.builder().bookingId(b.getId()).courtId(slot.courtId()).slotDate(slot.date())
                    .slotStartMinute(m).price(slotPrices.get(m)).rescheduleRequestId(r.getId())
                    .active(!originalStarts.contains(m)).build());
        em.flush();
        // Không có phụ thu → duyệt ngay; có phụ thu → PENDING_PAYMENT, FE chuyển sang màn thanh toán.
        if(q.extraAmount().signum()==0) approve(r,b);
        return r;
    }
    // Chỉ khi approve mới chuyển lịch: nhả slot cũ → flush → bật slot đích → sửa giờ/sân booking.
    // flush gửi SQL trong transaction, chưa phải commit; thứ tự này quan trọng với index slot active.
    // Giữ giá và giảm giá lúc đặt ban đầu; phụ thu có Payment riêng để đối soát và tích điểm riêng.
    private void approve(RescheduleRequest r, Booking b) {
        // Preserve target holds; release every previous active slot, including prior successful reschedules.
        for(var s:em.createQuery("select s from BookingSlot s where s.bookingId=:id and s.active=true",BookingSlot.class)
                .setParameter("id",b.getId()).getResultList()) if(!r.getId().equals(s.getRescheduleRequestId())) s.setActive(false);
        em.flush(); // Nhả slot cũ trước khi kích hoạt phần giao nhau, tránh vi phạm ux_slot_active.
        for (BookingSlot target : em.createQuery("select s from BookingSlot s where s.rescheduleRequestId=:request", BookingSlot.class)
                .setParameter("request", r.getId()).getResultList()) target.setActive(true);
        b.setCourtId(r.getNewCourtId()); b.setPlayDate(r.getNewDate()); b.setStartMinute(r.getNewStartMinute()); b.setEndMinute(r.getNewEndMinute());
        // Keep the original booking-time list price and all payment/discount snapshots (BR08/BR30).
        if(!r.isFree()) b.setRescheduleCount(b.getRescheduleCount()+1);
        b.setUpdatedAt(LocalDateTime.now()); r.setStatus(RescheduleStatus.APPROVED); r.setDecidedAt(LocalDateTime.now());
        support.notify(b.getPlayerId(),"RESCHEDULE_RESULT","Đổi lịch thành công cho "+b.getBookingCode(),b.getId());
        Location location = em.find(Location.class, b.getLocationId());
        Court court = em.find(Court.class, b.getCourtId());
        notifyVenue(location, "VENUE_RESCHEDULE_APPROVED", "Đổi lịch thành công",
                "Booking " + b.getBookingCode() + " tại " + location.getName()
                        + " đã chuyển sang " + court.getName() + ", " + b.getPlayDate()
                        + " lúc " + support.start(b).toLocalTime() + ".",
                "BOOKING", b.getId());
        em.flush(); // MatchService reads the new slot through JDBC in the same transaction.
        matches.onBookingRescheduled(b.getId());
    }
    // REJECTED/EXPIRED chỉ nhả slot của request hiện tại. Không nhả slot gốc, nên lịch cũ được giữ.
    // Payment chưa xác nhận đi cùng request cũng bị từ chối; không sửa giao dịch đã CONFIRMED.
    private void finish(RescheduleRequest r, Booking b, RescheduleStatus status) {
        r.setStatus(status); r.setDecidedAt(LocalDateTime.now()); support.release(b.getId(),r.getId());
        for(Payment p:em.createQuery("select p from Payment p where p.rescheduleRequestId=:id",Payment.class).setParameter("id",r.getId()).getResultList())
            if(p.getStatus()!=PaymentStatus.CONFIRMED) { p.setStatus(PaymentStatus.REJECTED); p.setRejectReason("Yêu cầu đổi lịch "+status); }
        String result = status == RescheduleStatus.EXPIRED ? "đã hết hạn" : "bị từ chối";
        support.notify(b.getPlayerId(), "RESCHEDULE_RESULT", "Yêu cầu đổi lịch " + result + ". Lịch cũ vẫn được giữ.", b.getId());
    }
    // Khi chưa gửi tiền: xét cả hạn giữ và hạn duyệt. Đã gửi chứng từ: chờ đến hạn duyệt.
    // Chỉ pending mới bị expire, nên job chạy lại không được đảo trạng thái APPROVED.
    private boolean expire(RescheduleRequest r,Booking b) {
        LocalDateTime now=LocalDateTime.now();
        if(pending(r) && ((r.getApproveDeadline()!=null && !now.isBefore(r.getApproveDeadline()))
                || (r.getStatus()==RescheduleStatus.PENDING_PAYMENT && r.getHoldExpiresAt()!=null && !now.isBefore(r.getHoldExpiresAt())))) {
            finish(r,b,RescheduleStatus.EXPIRED);
            support.notify(em.find(Location.class,b.getLocationId()).getOwnerId(), "RESCHEDULE_EXPIRED",
                    "Yêu cầu đổi lịch của " + b.getBookingCode() + " đã hết hạn, giữ lịch cũ", b.getId());
            return true;
        }
        return false;
    }
    public void expireFor(Booking b) { for(var r:all(b)) if(pending(r)) { em.refresh(r,LockModeType.PESSIMISTIC_WRITE); expire(r,b); } }
    public void rejectPending(Booking b) { for(var r:all(b)) if(pending(r)) { em.refresh(r,LockModeType.PESSIMISTIC_WRITE); finish(r,b,RescheduleStatus.REJECTED); } }
    public void expireRequest(Long id) {
        RescheduleRequest r=find(id); Booking b=support.booking(r.getBookingId()); em.refresh(r,LockModeType.PESSIMISTIC_WRITE); expire(r,b);
    }
    public PaymentProgress paymentForRequest(UserPrincipal user, Long requestId) {
        detail(user, requestId);
        return em.createQuery("select p from Payment p where p.rescheduleRequestId = :requestId order by p.id desc", Payment.class)
                .setParameter("requestId", requestId)
                .setMaxResults(1)
                .getResultList().stream()
                .findFirst()
                .map(payment -> new PaymentProgress(payment.getId(), payment.getStatus(), payment.getResubmitDeadline(),
                        payment.getResubmitReason(), Math.max(0, Payment.MAX_RESUBMITS - payment.getResubmitCount()),
                        payment.receivedSoFar(), payment.remainingAmount(), payment.getReceiptNo(),
                        payment.getConfirmedAt(), payment.getRejectReason(), payment.getSubmittedAt()))
                .orElse(null);
    }

    public Instructions instructions(UserPrincipal u,Long id) {
        RescheduleRequest request = detail(u, id);
        Booking booking = support.booking(request.getBookingId());
        Location location = em.find(Location.class, booking.getLocationId());
        String qrPath = location.getQrImagePath() == null ? null : "/api/reschedule-requests/" + id + "/payment-instructions/qr";
        PaymentProgress progress = request.getStatus() == RescheduleStatus.AWAITING_CONFIRMATION
                ? paymentForRequest(u, id) : null;
        BigDecimal due = progress != null && progress.status() == PaymentStatus.RESUBMIT_REQUESTED
                ? progress.remainingAmount() : request.getExtraAmount();
        return new Instructions(id, due, request.getHoldExpiresAt(), request.getApproveDeadline(),
                location.getBankName(), location.getBankAccountNo(), location.getBankAccountHolder(), qrPath,
                booking.getBookingCode() + " DL" + id);
    }
    public org.springframework.core.io.Resource qr(UserPrincipal u,Long id) {
        RescheduleRequest request=detail(u,id);
        String path=em.find(Location.class,support.booking(request.getBookingId()).getLocationId()).getQrImagePath();
        if(path==null) throw new AppException("Chưa có ảnh QR",HttpStatus.NOT_FOUND);
        return storage.load(path);
    }
    // Ảnh chứng từ chỉ đưa request sang AWAITING_CONFIRMATION, chưa chứng minh tiền đã vào tài khoản.
    // Nếu vừa hết hạn, trả request EXPIRED để transaction commit việc nhả slot; throw có thể rollback expiry.
    public RescheduleRequest submit(UserPrincipal u,Long id,MultipartFile proof) {
        RescheduleRequest r=detail(u,id);
        Booking locked=support.booking(r.getBookingId());em.refresh(r,LockModeType.PESSIMISTIC_WRITE);expire(r,locked);
        if(r.getStatus()==RescheduleStatus.EXPIRED) return r; // persist expiry instead of rolling it back with an exception
        if(r.getStatus()!=RescheduleStatus.PENDING_PAYMENT) throw new AppException("Yêu cầu không chờ phụ thu",HttpStatus.CONFLICT);
        if (proof == null || proof.isEmpty()) throw new AppException("Vui lòng đính kèm ảnh chứng từ (MSG49)");
        Payment p=Payment.builder().locationId(locked.getLocationId()).rescheduleRequestId(id).amountDue(r.getExtraAmount())
                .submittedAt(LocalDateTime.now()).build(); em.persist(p);em.flush();
        em.persist(PaymentProof.builder().paymentId(p.getId()).imagePath(storage.storeImage(proof,"payment-proofs")).build());
        r.setStatus(RescheduleStatus.AWAITING_CONFIRMATION);
        notifyProofSubmitted(locked, p, false);
        return r;
    }
    // Staff/Owner yêu cầu bổ sung có thể ghi số tiền đã nhận một phần và lý do.
    // Request đổi lịch vẫn chờ xác nhận; trạng thái yêu cầu gửi lại nằm ở Payment.RESUBMIT_REQUESTED.
    // transferPolicy kiểm quyền Staff theo thời gian xử lý, không chỉ dựa vào nút FE đang bật/tắt.
    public RescheduleRequest requestResubmission(UserPrincipal u,Long paymentId,com.sep490.bms.dto.payment.ResubmitRequest input) {
        Payment observed=em.find(Payment.class,paymentId);
        if(observed==null || observed.getRescheduleRequestId()==null) throw new AppException("Không tìm thấy phụ thu",HttpStatus.NOT_FOUND);
        RescheduleRequest r=find(observed.getRescheduleRequestId()); Booking b=support.booking(r.getBookingId());
        if(!access.selectedLocation(u).getId().equals(b.getLocationId())) throw new AppException("Sai địa điểm",HttpStatus.FORBIDDEN);
        em.refresh(r,LockModeType.PESSIMISTIC_WRITE); Payment p=support.lock(Payment.class,paymentId);
        if(expire(r,b)) return r;
        if(r.getStatus()!=RescheduleStatus.AWAITING_CONFIRMATION || p.getStatus()!=PaymentStatus.AWAITING_CONFIRMATION)
            throw new AppException("Thanh toán không chờ xác nhận",HttpStatus.CONFLICT);
        transferPolicy.requireStaffMayDecide(u,p,LocalDateTime.now()); // D174
        if(input.playerAtFault() && p.noResubmitLeft()) { finish(r,b,RescheduleStatus.REJECTED); return r; }
        if (input.receivedAmount() != null) {
            if (!p.acceptsPartialAmount(input.receivedAmount())) {
                throw new AppException("Số đã nhận phải từ số đã ghi nhận đến dưới tổng phụ thu");
            }
            p.setReceivedAmount(input.receivedAmount());
        }
        p.requestResubmission(input.reason().trim(),r.getApproveDeadline(),input.playerAtFault());
        BigDecimal remaining = p.remainingAmount();
        support.notify(b.getPlayerId(),"PAYMENT_RESUBMIT","Cần bổ sung thanh toán phụ thu: "+input.reason()
                + ". Số tiền còn thiếu: " + remaining.toPlainString() + " đ.",b.getId());
        return r;
    }
    public RescheduleRequest resubmit(UserPrincipal u,Long paymentId,MultipartFile proof) {
        Payment observed=em.find(Payment.class,paymentId);
        if(observed==null || observed.getRescheduleRequestId()==null) throw new AppException("Không tìm thấy phụ thu",HttpStatus.NOT_FOUND);
        RescheduleRequest r=find(observed.getRescheduleRequestId()); Booking b=support.booking(r.getBookingId());support.player(u,b);
        em.refresh(r,LockModeType.PESSIMISTIC_WRITE);Payment p=support.lock(Payment.class,paymentId);
        if(expire(r,b)) return r;
        if(r.getStatus()!=RescheduleStatus.AWAITING_CONFIRMATION || p.getStatus()!=PaymentStatus.RESUBMIT_REQUESTED)
            throw new AppException("Chưa được yêu cầu bổ sung",HttpStatus.CONFLICT);
        if(proof==null || proof.isEmpty()) throw new AppException("Cần ảnh chứng từ bổ sung (MSG106)");
        em.persist(PaymentProof.builder().paymentId(p.getId()).imagePath(storage.storeImage(proof,"payment-proofs")).build());
        p.resubmitted(LocalDateTime.now());
        notifyProofSubmitted(b, p, true);
        return r;
    }

    /**
     * Báo Owner và Staff có phụ thu đổi lịch chờ xác nhận. Tham chiếu tới chính giao dịch phụ thu
     * (RESCHEDULE_PAYMENT, Payment.id) để bấm thông báo mở đúng yêu cầu; địa điểm suy ra từ payment.location_id.
     */
    private void notifyProofSubmitted(Booking booking, Payment payment, boolean resubmitted) {
        Location location = em.find(Location.class, booking.getLocationId());
        String action = resubmitted ? "đã gửi lại" : "đã gửi";
        notifyVenue(location, "RESCHEDULE_PROOF_SUBMITTED", "Phụ thu đổi lịch chờ xác nhận",
                "Người chơi " + action + " chứng từ phụ thu " + payment.getAmountDue().toPlainString()
                        + " đ cho booking " + booking.getBookingCode() + " tại " + location.getName() + ".",
                "RESCHEDULE_PAYMENT", payment.getId());
    }

    private void notifyVenue(Location location, String type, String title, String content, String refType, Long refId) {
        List<Long> recipients = new ArrayList<>();
        recipients.add(location.getOwnerId());
        accounts.findByRoleAndLocationId(Role.STAFF, location.getId()).stream()
                .filter(account -> account.getStatus() == AccountStatus.ACTIVE)
                .forEach(account -> recipients.add(account.getId()));
        for (Long recipient : recipients) {
            em.persist(Notification.builder().recipientId(recipient).type(type).title(title)
                    .content(content).refType(refType).refId(refId).build());
        }
    }
    /** UC21 reschedule-payment endpoints delegate here; booking payments use Minh's PaymentService. */
    // F4 phụ thu nối F5/F6: khóa/kiểm trạng thái → kiểm lại sân đích → xác nhận tiền → approve → tích điểm.
    // Cần kiểm lại sân vì giờ mở cửa/bảo trì có thể thay đổi từ lúc giữ slot đến lúc duyệt.
    // confirm=false cần lý do và giữ lịch cũ; không dùng handler này cho Payment của booking gốc.
    public RescheduleRequest decidePayment(UserPrincipal u,Long paymentId,boolean confirm,ReschedulePaymentDecision input) {
        Payment observed=em.find(Payment.class,paymentId);
        if(observed==null) throw new AppException("Không tìm thấy thanh toán",HttpStatus.NOT_FOUND);
        if(observed.getRescheduleRequestId()==null) throw new AppException("Không tìm thấy thanh toán phụ thu đổi lịch",HttpStatus.NOT_FOUND);
        RescheduleRequest r=find(observed.getRescheduleRequestId()); Booking b=support.booking(r.getBookingId());
        if(!access.selectedLocation(u).getId().equals(b.getLocationId())) throw new AppException("Sai địa điểm",HttpStatus.FORBIDDEN);
        em.refresh(r,LockModeType.PESSIMISTIC_WRITE); Payment p=support.lock(Payment.class,paymentId);
        if(expire(r,b)) return r;
        if(r.getStatus()!=RescheduleStatus.AWAITING_CONFIRMATION || p.getStatus()!=PaymentStatus.AWAITING_CONFIRMATION)
            throw new AppException("Thanh toán đã được xử lý",HttpStatus.CONFLICT);
        transferPolicy.requireStaffMayDecide(u,p,LocalDateTime.now()); // D174
        if(confirm) {
            support.confirmed(b);
            Court target=support.lock(Court.class,r.getNewCourtId());
            boolean usable=target.isActive() && availability.courtAvailableOn(target,r.getNewDate())
                    && "ACTIVE".equals(em.find(Location.class,b.getLocationId()).getStatus())
                    && availability.openingWindow(b.getLocationId(),r.getNewDate()).filter(w->w.covers(r.getNewStartMinute(),r.getNewEndMinute())).isPresent();
            Set<Integer> maintenance=availability.maintenanceStarts(List.of(target.getId()),r.getNewDate()).getOrDefault(target.getId(),Set.of());
            for(int m=r.getNewStartMinute();m<r.getNewEndMinute();m+=30) if(maintenance.contains(m)) usable=false;
            if(!usable) { finish(r,b,RescheduleStatus.REJECTED); return r; }
            BigDecimal received=input==null || input.receivedAmount()==null ? p.getAmountDue() : input.receivedAmount();
            if(received.compareTo(p.getAmountDue())<0) throw new AppException("Số tiền nhận chưa đủ");
            p.setReceivedAmount(received);p.setStatus(PaymentStatus.CONFIRMED);p.setConfirmedAt(LocalDateTime.now());p.setConfirmedBy(u.getId());
            p.setReceiptNo("RS"+p.getId()); approve(r,b); em.flush(); points.accrueForConfirmedPayment(p.getId());
            if(received.compareTo(p.getAmountDue())>0) support.notify(em.find(Location.class,b.getLocationId()).getOwnerId(),"PAYMENT_OVERPAID","Có thanh toán phụ thu chuyển thừa",b.getId());
        } else {
            if(input==null || input.reason()==null || input.reason().isBlank()) throw new AppException("Cần lý do từ chối");
            finish(r,b,RescheduleStatus.REJECTED); p.setRejectReason(input.reason().trim()); p.setConfirmedBy(u.getId());
        }
        return r;
    }
}
