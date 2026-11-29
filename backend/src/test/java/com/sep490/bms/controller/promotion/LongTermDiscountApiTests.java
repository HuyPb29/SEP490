package com.sep490.bms.controller.promotion;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sep490.bms.dto.booking.*;
import com.sep490.bms.dto.promotion.*;
import com.sep490.bms.entity.account.*;
import com.sep490.bms.entity.location.*;
import com.sep490.bms.entity.booking.BookingPackage;
import com.sep490.bms.entity.enums.*;
import com.sep490.bms.entity.promotion.Voucher;
import com.sep490.bms.repository.account.AccountRepository;
import com.sep490.bms.repository.location.LocationRepository;
import com.sep490.bms.repository.promotion.*;
import com.sep490.bms.security.*;
import com.sep490.bms.service.booking.PackageService;
import com.sep490.bms.service.promotion.VoucherService;
import jakarta.persistence.EntityManager;

/** Chạy trên BMS_Test; mỗi ca rollback toàn bộ dữ liệu tạo ra. */
@SpringBootTest @Transactional
class LongTermDiscountApiTests {
    @Autowired WebApplicationContext context;
    @Autowired ObjectMapper json;
    @Autowired AccountRepository accounts;
    @Autowired LocationRepository locations;
    @Autowired VoucherRepository vouchers;
    @Autowired VoucherUsageRepository usages;
    @Autowired JwtTokenProvider jwt;
    @Autowired PackageService packages;
    @Autowired com.sep490.bms.service.booking.BookingService singleBookings;
    @Autowired VoucherService voucherService;
    @Autowired com.sep490.bms.service.notification.NotificationService notifications;
    @Autowired EntityManager em;
    @Autowired JdbcTemplate jdbc;
    MockMvc mvc;
    Account owner,player;
    Location location;
    Court court;
    LocalDate first=LocalDate.now().plusDays(2),last=LocalDate.now().plusDays(3);

    @BeforeEach void setup() {
        mvc=MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        owner=account(Role.OWNER); player=account(Role.PLAYER);
        location=locations.saveAndFlush(Location.builder().ownerId(owner.getId()).name("Ưu đãi gói kiểm thử").address("Địa chỉ kiểm thử")
                .contactPhone("0901234567").latitude(BigDecimal.ONE).longitude(BigDecimal.ONE).bankName("Test Bank")
                .bankAccountNo("12345678").bankAccountHolder("Test Owner").qrImagePath("test-qr.png").build());
        court=Court.builder().locationId(location.getId()).name("Sân A").active(true).build(); em.persist(court); em.flush();
        for(int day=1;day<=7;day++) em.persist(OpeningHour.builder().locationId(location.getId()).dayOfWeek(day).openMinute(360).closeMinute(1320).build());
        em.persist(PriceRule.builder().courtId(court.getId()).applyDays("1111111").startMinute(360).endMinute(1320)
                .pricePerSlot(BigDecimal.valueOf(1250000)).validFrom(LocalDate.now().minusDays(1)).build()); em.flush();
    }
    Account account(Role role) {
        String unique=UUID.randomUUID().toString().replace("-","").substring(0,12);
        return accounts.saveAndFlush(Account.builder().username("lt"+unique).email(unique+"@example.com")
                .phone("0"+String.format("%09d",Math.floorMod((long)unique.hashCode(),1000000000L)))
                .fullName("Kiểm thử ưu đãi").passwordHash("test-only-unused-hash").role(role)
                .locationId(role==Role.STAFF ? location.getId() : null).status(AccountStatus.ACTIVE).build());
    }
    String token(Account account) {return "Bearer "+jwt.generateToken(account);}
    Voucher offer(long threshold,long discount) throws Exception {
        var request=new LongTermDiscountRequest("Gói từ "+threshold,BigDecimal.valueOf(threshold),BigDecimal.valueOf(discount));
        String result=mvc.perform(post("/api/owner/long-term-discounts").header("Authorization",token(owner)).header("X-Location-Id",location.getId())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(request))).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return vouchers.findById(json.readTree(result).at("/data/id").asLong()).orElseThrow();
    }
    PackageRequest request(String voucherCode) {
        return new PackageRequest(PackageType.CUSTOM,court.getId(),null,null,null,List.of(
                new PackageRequest.Session(first,court.getId(),600,660),new PackageRequest.Session(last,court.getId(),600,660)),null,voucherCode,null,null);
    }
    @Test void bookingCreationNotifiesOnlyOwnerAndActiveStaffOnceForSingleAndWholePackage() {
        var staff=account(Role.STAFF); staff.setLocationId(location.getId()); accounts.saveAndFlush(staff);
        var locked=account(Role.STAFF); locked.setLocationId(location.getId()); locked.setStatus(AccountStatus.LOCKED); accounts.saveAndFlush(locked);
        var second=locations.saveAndFlush(Location.builder().ownerId(owner.getId()).name("Địa điểm khác").address("Test")
                .contactPhone("0901234567").latitude(BigDecimal.ONE).longitude(BigDecimal.ONE).build());
        var foreign=account(Role.STAFF); foreign.setLocationId(second.getId()); accounts.saveAndFlush(foreign);
        var single=singleBookings.createSingleBooking(UserPrincipal.create(player),
                new com.sep490.bms.dto.request.BookingRequest(court.getId(),first,720,780,null,null,null,null,null));
        var pkg=packages.create(UserPrincipal.create(player),request(null)); em.flush();
        for (var ref:List.of(Map.entry("BOOKING",single.getId()),Map.entry("PACKAGE",pkg.getId()))) {
            var recipients=jdbc.queryForList("SELECT recipient_id FROM notification WHERE type='BOOKING_CREATED' AND ref_type=? AND ref_id=? ORDER BY recipient_id",Long.class,ref.getKey(),ref.getValue());
            assertThat(recipients).containsExactlyInAnyOrder(owner.getId(),staff.getId());
            assertThat(recipients).doesNotContain(player.getId(),locked.getId(),foreign.getId());
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notification WHERE type='BOOKING_CREATED' AND ref_type='BOOKING' AND ref_id IN (SELECT id FROM booking WHERE package_id=?)",Integer.class,pkg.getId())).isZero();
    }
    @Test void rollbackOfBookingAlsoRollsBackOperatorNotifications() {
        var created=singleBookings.createSingleBooking(UserPrincipal.create(player),
                new com.sep490.bms.dto.request.BookingRequest(court.getId(),first,720,780,null,null,null,null,null));
        em.flush();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notification WHERE type='BOOKING_CREATED' AND ref_type='BOOKING' AND ref_id=?",Integer.class,created.getId())).isEqualTo(1);
        org.springframework.test.context.transaction.TestTransaction.flagForRollback();
        org.springframework.test.context.transaction.TestTransaction.end();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notification WHERE type='BOOKING_CREATED' AND ref_type='BOOKING' AND ref_id=?",Integer.class,created.getId())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM booking WHERE id=?",Integer.class,created.getId())).isZero();
    }
    @Test void autoDiscountIsImmediateNoExpiryNoGrantAndSurvivesLaterConfigurationChange() throws Exception {
        Voucher automatic=offer(5000000,200000);
        assertThat(automatic.getValidFrom()).isNull(); assertThat(automatic.getValidTo()).isNull();
        var quote=packages.preview(UserPrincipal.create(player),request(null));
        assertThat(quote.getListAmount()).isEqualByComparingTo("5000000");
        assertThat(quote.getVoucherDiscount()).isEqualByComparingTo("200000");
        assertThat(quote.getFinalAmount()).isEqualByComparingTo("4800000");
        assertThat(quote.getDiscountSource()).isEqualTo("LONG_TERM");
        var created=packages.create(UserPrincipal.create(player),request(null)); em.flush();
        assertThat(created.getFinalAmount()).isEqualByComparingTo("4800000");
        assertThat(jdbc.queryForObject("SELECT SUM(voucher_discount) FROM booking WHERE package_id=?",BigDecimal.class,created.getId())).isEqualByComparingTo("200000");
        assertThat(usages.findByPackageId(created.getId()).orElseThrow().getVoucherId()).isEqualTo(automatic.getId());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM voucher_grant WHERE voucher_id=?",Integer.class,automatic.getId())).isZero();
        int version=automatic.getVersion();
        var update=new LongTermDiscountUpdateRequest(version,true,new LongTermDiscountRequest("Giảm mới",BigDecimal.valueOf(5000000),BigDecimal.valueOf(300000)));
        mvc.perform(patch("/api/owner/long-term-discounts/"+automatic.getId()).header("Authorization",token(owner)).header("X-Location-Id",location.getId())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(update))).andExpect(status().isOk());
        assertThat(em.find(BookingPackage.class,created.getId()).getFinalAmount()).isEqualByComparingTo("4800000");
        var stored=em.find(BookingPackage.class,created.getId()); stored.setStatus(BookingStatus.EXPIRED);
        voucherService.restoreForFailedPackage(created.getId()); voucherService.restoreForFailedPackage(created.getId()); em.flush();
        assertThat(vouchers.findById(automatic.getId()).orElseThrow().getUsedCount()).isZero();
        assertThat(vouchers.findById(automatic.getId()).orElseThrow().getBudgetUsed()).isZero();
    }
    @Test void higherManualVoucherReplacesAutomaticInsteadOfStacking() throws Exception {
        var automatic=offer(5000000,200000);
        var manual=vouchers.saveAndFlush(Voucher.builder().locationId(location.getId()).name("Giảm 500 nghìn").code("BETTER")
                .source(VoucherSource.CAMPAIGN).targetGroup(VoucherTargetGroup.ALL_PLAYERS).discountType(DiscountType.AMOUNT)
                .discountValue(BigDecimal.valueOf(500000)).maxUsesPerPlayer(5).maxTotalUses(100).budget(BigDecimal.valueOf(2000000)).status(VoucherStatus.PUBLISHED).build());
        var quote=packages.preview(UserPrincipal.create(player),request("BETTER"));
        assertThat(quote.getVoucherDiscount()).isEqualByComparingTo("500000"); assertThat(quote.getFinalAmount()).isEqualByComparingTo("4500000");
        assertThat(quote.getDiscountSource()).isEqualTo("VOUCHER");
        var created=packages.create(UserPrincipal.create(player),request("BETTER")); em.flush();
        assertThat(usages.findByPackageId(created.getId()).orElseThrow().getVoucherId()).isEqualTo(manual.getId());
        assertThat(automatic.getUsedCount()).isZero();
    }
    @Test void lowerManualVoucherDoesNotLoseTheAutomaticDiscount() throws Exception {
        var automatic=offer(5000000,200000);
        vouchers.saveAndFlush(Voucher.builder().locationId(location.getId()).name("Giảm nhỏ").code("SMALL")
                .source(VoucherSource.CAMPAIGN).targetGroup(VoucherTargetGroup.ALL_PLAYERS).discountType(DiscountType.AMOUNT)
                .discountValue(BigDecimal.valueOf(50000)).maxUsesPerPlayer(5).maxTotalUses(100).budget(BigDecimal.valueOf(2000000)).status(VoucherStatus.PUBLISHED).build());
        var quote=packages.preview(UserPrincipal.create(player),request("SMALL"));
        assertThat(quote.getVoucherDiscount()).isEqualByComparingTo("200000"); assertThat(quote.getDiscountSource()).isEqualTo("LONG_TERM");
        var created=packages.create(UserPrincipal.create(player),request("SMALL")); em.flush();
        assertThat(usages.findByPackageId(created.getId()).orElseThrow().getVoucherId()).isEqualTo(automatic.getId());
    }
    @Test void ordinaryDayOrderNeverGetsAutomaticPackageDiscount() throws Exception {
        offer(1000000,100000);
        var order=new BookingOrderRequest(first,List.of(new BookingOrderRequest.Range(court.getId(),600,630),
                new BookingOrderRequest.Range(court.getId(),660,690)),null,null,null,null,null);
        var quote=packages.previewOrder(UserPrincipal.create(player),order);
        assertThat(quote.getVoucherDiscount()).isZero(); assertThat(quote.getLongTermDiscount()).isNull();
    }
    @Test void configValidationDuplicateThresholdRoleAndStaleVersion() throws Exception {
        var automatic=offer(5000000,200000);
        var invalid=new LongTermDiscountRequest("Sai",BigDecimal.valueOf(5000000),BigDecimal.valueOf(5000000));
        mvc.perform(post("/api/owner/long-term-discounts").header("Authorization",token(owner)).header("X-Location-Id",location.getId())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(invalid))).andExpect(status().isBadRequest());
        var settings=new LongTermDiscountRequest("Trùng mốc",BigDecimal.valueOf(5000000),BigDecimal.valueOf(100000));
        mvc.perform(post("/api/owner/long-term-discounts").header("Authorization",token(owner)).header("X-Location-Id",location.getId())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(settings))).andExpect(status().isConflict());
        mvc.perform(post("/api/owner/long-term-discounts").header("Authorization",token(player)).header("X-Location-Id",location.getId())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(settings))).andExpect(status().isForbidden());
        var stale=new LongTermDiscountUpdateRequest(automatic.getVersion()+1,false,settings);
        mvc.perform(patch("/api/owner/long-term-discounts/"+automatic.getId()).header("Authorization",token(owner)).header("X-Location-Id",location.getId())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(stale))).andExpect(status().isConflict());
    }
    @Test void stoppedRuleDoesNotApplyAndCanBeReactivated() throws Exception {
        var automatic=offer(5000000,200000);
        var settings=new LongTermDiscountRequest("Ưu đãi dài hạn",BigDecimal.valueOf(5000000),BigDecimal.valueOf(200000));
        var off=new LongTermDiscountUpdateRequest(automatic.getVersion(),false,settings);
        mvc.perform(patch("/api/owner/long-term-discounts/"+automatic.getId()).header("Authorization",token(owner)).header("X-Location-Id",location.getId())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(off))).andExpect(status().isOk());
        assertThat(packages.preview(UserPrincipal.create(player),request(null)).getVoucherDiscount()).isZero();
        var on=new LongTermDiscountUpdateRequest(automatic.getVersion(),true,settings);
        mvc.perform(patch("/api/owner/long-term-discounts/"+automatic.getId()).header("Authorization",token(owner)).header("X-Location-Id",location.getId())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(on))).andExpect(status().isOk());
        assertThat(packages.preview(UserPrincipal.create(player),request(null)).getVoucherDiscount()).isEqualByComparingTo("200000");
    }
    @Test void ownerCannotEditAnotherVenuesRule() throws Exception {
        var automatic=offer(5000000,200000);
        var other=account(Role.OWNER);
        var second=locations.saveAndFlush(Location.builder().ownerId(other.getId()).name("Địa điểm khác").address("Khác")
                .contactPhone("0901234567").latitude(BigDecimal.ONE).longitude(BigDecimal.ONE).build());
        var update=new LongTermDiscountUpdateRequest(automatic.getVersion(),false,
                new LongTermDiscountRequest("Không được sửa",BigDecimal.valueOf(5000000),BigDecimal.valueOf(200000)));
        mvc.perform(patch("/api/owner/long-term-discounts/"+automatic.getId()).header("Authorization",token(other)).header("X-Location-Id",second.getId())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(update))).andExpect(status().isForbidden());
        assertThat(automatic.getStatus()).isEqualTo(VoucherStatus.PUBLISHED);
    }
    @Test void welcomePackageClaimIsOnceAndConfirmedPackageEndsNewPlayerEligibility() {
        var welcome=vouchers.saveAndFlush(Voucher.builder().locationId(location.getId()).code("WELCOME").name("Người mới")
                .source(VoucherSource.CAMPAIGN).targetGroup(VoucherTargetGroup.NEW_PLAYERS).discountType(DiscountType.AMOUNT)
                .discountValue(BigDecimal.valueOf(200000)).maxUsesPerPlayer(1).status(VoucherStatus.PUBLISHED).build());
        var created=packages.create(UserPrincipal.create(player),request("WELCOME")); em.flush();
        var selection=new VoucherSelection("WELCOME",null);
        voucherService.consumeForPackage(created.getId(),selection);
        assertThat(usages.countNewPlayerUsesAtLocation(player.getId(),location.getId())).isEqualTo(1);
        assertThatThrownBy(() -> voucherService.check(UserPrincipal.create(player),new VoucherCheckRequest(location.getId(),BigDecimal.valueOf(5000000),selection)))
                .hasMessageContaining("ưu đãi người mới");
        em.persist(com.sep490.bms.entity.payment.Payment.builder().locationId(location.getId()).packageId(created.getId())
                .amountDue(created.getFinalAmount()).status(PaymentStatus.CONFIRMED).confirmedBy(owner.getId()).confirmedAt(LocalDateTime.now()).build());
        em.find(BookingPackage.class,created.getId()).setStatus(BookingStatus.CANCELLED_BY_FACILITY);
        voucherService.restoreForFailedPackage(created.getId()); em.flush();
        assertThat(welcome.getUsedCount()).isZero();
        assertThatThrownBy(() -> voucherService.check(UserPrincipal.create(player),new VoucherCheckRequest(location.getId(),BigDecimal.valueOf(5000000),selection)))
                .hasMessageContaining("Player mới");
    }
    @Test void expiryJobKeepsWelcomeOpenButStillExpiresEvents() {
        var welcome=vouchers.saveAndFlush(Voucher.builder().locationId(location.getId()).code("WELCOME").name("Người mới")
                .source(VoucherSource.CAMPAIGN).targetGroup(VoucherTargetGroup.NEW_PLAYERS).discountType(DiscountType.AMOUNT)
                .discountValue(BigDecimal.valueOf(10000)).validTo(LocalDate.now().minusDays(1)).status(VoucherStatus.PUBLISHED).build());
        var event=vouchers.saveAndFlush(Voucher.builder().locationId(location.getId()).code("EVENT").name("Sự kiện")
                .source(VoucherSource.CAMPAIGN).targetGroup(VoucherTargetGroup.ALL_PLAYERS).discountType(DiscountType.AMOUNT)
                .discountValue(BigDecimal.valueOf(10000)).validTo(LocalDate.now().minusDays(1)).status(VoucherStatus.PUBLISHED).build());
        // Test đã có transaction; gọi trực tiếp để không cần bật scheduler nền trên DB kiểm thử.
        new com.sep490.bms.scheduler.VoucherExpiryJob(vouchers, locations, notifications)
                .warnExpiredVouchers(); em.flush(); em.refresh(welcome); em.refresh(event);
        assertThat(welcome.getStatus()).isEqualTo(VoucherStatus.PUBLISHED); assertThat(event.getStatus()).isEqualTo(VoucherStatus.EXPIRED);
    }
    @Test void automaticVoucherCannotBeEnteredManuallyOrExposedAsCampaign() throws Exception {
        var automatic=offer(5000000,200000);
        mvc.perform(get("/api/locations/"+location.getId()+"/vouchers")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content").isEmpty());
        mvc.perform(get("/api/owner/vouchers").header("Authorization",token(owner)).header("X-Location-Id",location.getId()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.content").isEmpty());
        assertThatThrownBy(() -> voucherService.check(UserPrincipal.create(player),new VoucherCheckRequest(location.getId(),BigDecimal.valueOf(5000000),new VoucherSelection(automatic.getCode(),null))))
                .hasMessageContaining("chỉ được tự động");
    }
}
