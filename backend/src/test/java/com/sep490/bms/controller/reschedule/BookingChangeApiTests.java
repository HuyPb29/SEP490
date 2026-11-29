package com.sep490.bms.controller.reschedule;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sep490.bms.dto.request.*;
import com.sep490.bms.entity.account.Account;
import com.sep490.bms.entity.account.AccountStatus;
import com.sep490.bms.entity.account.Role;
import com.sep490.bms.entity.location.Location;
import com.sep490.bms.entity.booking.*;
import com.sep490.bms.entity.enums.*;
import com.sep490.bms.entity.location.*;
import com.sep490.bms.entity.payment.Payment;
import com.sep490.bms.entity.reschedule.*;
import com.sep490.bms.repository.account.AccountRepository;
import com.sep490.bms.repository.location.LocationRepository;
import com.sep490.bms.security.*;
import com.sep490.bms.service.booking.PackageService;
import com.sep490.bms.service.reschedule.*;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

/**
 * Kiểm thử tích hợp đổi lịch, xác nhận phụ thu, hủy booking, xử lý booking bị ảnh hưởng và hoàn tiền.
 */
@SpringBootTest(properties="app.booking-change.jobs-enabled=false")
class BookingChangeApiTests {
    @Test void customerCancellationIsRejectedByApiAndDatabase() throws Exception {
        mvc.perform(post("/api/owner/bookings/"+booking.getId()+"/cancel")
                .header("Authorization",token(owner)).header("X-Location-Id",location.getId())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"cause\":\"WALK_IN_CUSTOMER_REQUEST\",\"reason\":\"Khách yêu cầu hủy\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/bookings/"+booking.getId()+"/cancel").header("Authorization",token(player)))
                .andExpect(status().isNotFound());
        assertThatThrownBy(() -> jdbc.update("UPDATE booking SET status=? WHERE id=?","CANCELLED_BY_PLAYER",booking.getId()))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(bookingStatus()).isEqualTo("CONFIRMED");
    }
    private String overlappingSlot() throws Exception {
        jdbc.update("delete from booking_slot where booking_id=?", booking.getId());
        jdbc.update("update booking set start_minute=450,end_minute=600 where id=?", booking.getId());
        jdbc.update("update booking set list_amount=250000,voucher_discount=25000,final_amount=225000 where id=?", booking.getId());
        jdbc.update("update payment set amount_due=225000,received_amount=225000 where booking_id=?", booking.getId());
        for (int minute = 450; minute < 600; minute += 30) {
            jdbc.update("insert into booking_slot(booking_id,court_id,slot_date,slot_start_minute,price,is_active) values(?,?,?,?,50000,1)",
                    booking.getId(), court, booking.getPlayDate(), minute);
        }
        return json.writeValueAsString(new ReschedulePreviewRequest(court, booking.getPlayDate(), 510, 660));
    }

    private Long createOverlappingRequest() throws Exception {
        String body = overlappingSlot();
        String path = "/api/bookings/" + booking.getId() + "/reschedule-requests";
        mvc.perform(post(path + "/preview").header("Authorization", token(player))
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk());
        var response = mvc.perform(post(path).header("Authorization", token(player))
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isCreated()).andReturn();
        return json.readTree(response.getResponse().getContentAsString()).at("/data/id").asLong();
    }

    @Test void overlappingRescheduleKeepsBothRangesThenPromotesAllTargetSlots() throws Exception {
        Long id = createOverlappingRequest();
        assertThat(active(booking.getPlayDate())).isEqualTo(7);
        mvc.perform(paymentProof(id)).andExpect(status().isOk());
        Long payment = jdbc.queryForObject("select id from payment where reschedule_request_id=?", Long.class, id);
        mvc.perform(post("/api/staff/reschedule-payments/" + payment + "/confirm")
                .header("Authorization", token(owner)).header("X-Location-Id", location.getId()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("APPROVED"));
        assertThat(jdbc.queryForList("select slot_start_minute from booking_slot where booking_id=? and is_active=1 order by slot_start_minute",
                Integer.class, booking.getId())).containsExactly(510, 540, 570, 600, 630);
        assertThat(jdbc.queryForObject("select start_minute from booking where id=?", Integer.class, booking.getId())).isEqualTo(510);
        assertThat(jdbc.queryForObject("select end_minute from booking where id=?", Integer.class, booking.getId())).isEqualTo(660);
    }

    @Test void overlappingRescheduleExpiryPreservesEveryOriginalSlot() throws Exception {
        Long id = createOverlappingRequest();
        jdbc.update("update reschedule_request set hold_expires_at=? where id=?", LocalDateTime.now().minusMinutes(1), id);
        reschedules.expireRequest(id);
        reschedules.expireRequest(id);
        assertThat(jdbc.queryForList("select slot_start_minute from booking_slot where booking_id=? and is_active=1 order by slot_start_minute",
                Integer.class, booking.getId())).containsExactly(450, 480, 510, 540, 570);
        assertThat(bookingStatus()).isEqualTo("CONFIRMED");
    }

    @Test void overlappingRescheduleWithoutExtraAppliesImmediately() throws Exception {
        String body = overlappingSlot();
        jdbc.update("update price_rule set price_per_slot=50000 where court_id=?", court);
        mvc.perform(post("/api/bookings/" + booking.getId() + "/reschedule-requests")
                .header("Authorization", token(player)).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.status").value("APPROVED"));
        assertThat(jdbc.queryForList("select slot_start_minute from booking_slot where booking_id=? and is_active=1 order by slot_start_minute",
                Integer.class, booking.getId())).containsExactly(510, 540, 570, 600, 630);
    }

    @Test void overlappingRescheduleRejectionPreservesEveryOriginalSlot() throws Exception {
        Long id = createOverlappingRequest();
        mvc.perform(paymentProof(id)).andExpect(status().isOk());
        Long payment = jdbc.queryForObject("select id from payment where reschedule_request_id=?", Long.class, id);
        mvc.perform(post("/api/staff/reschedule-payments/" + payment + "/reject")
                .header("Authorization", token(owner)).header("X-Location-Id", location.getId())
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Chưa nhận được tiền\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("REJECTED"));
        assertThat(jdbc.queryForList("select slot_start_minute from booking_slot where booking_id=? and is_active=1 order by slot_start_minute",
                Integer.class, booking.getId())).containsExactly(450, 480, 510, 540, 570);
    }

    @Test void unpaidRescheduleHoldsNewSlotsForTenMinutesUnderD171() throws Exception {
        LocalDateTime before = LocalDateTime.now();
        Long requestId = create(660);
        LocalDateTime after = LocalDateTime.now();
        LocalDateTime expiry = jdbc.queryForObject(
                "select hold_expires_at from reschedule_request where id=?", LocalDateTime.class, requestId);
        assertThat(expiry).isBetween(before.plusMinutes(10).minusSeconds(1), after.plusMinutes(10).plusSeconds(1));
        assertThat(expiry).isBefore(jdbc.queryForObject(
                "select approve_deadline from reschedule_request where id=?", LocalDateTime.class, requestId));
        assertThat(active(booking.getPlayDate())).isEqualTo(2);
        assertThat(active(LocalDate.now().plusDays(3))).isEqualTo(2);
    }

    @Test void extraPaymentSupportsResubmissionAndPlayerCanReadItsProof() throws Exception {
        Account staff = createStaff(AccountStatus.ACTIVE);
        Account disabledStaff = createStaff(AccountStatus.DISABLED);
        Long id=create(660);
        mvc.perform(post("/api/reschedule-requests/" + id + "/payments").header("Authorization", token(player)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.success").value(false));
        assertThat(jdbc.queryForObject("select count(*) from payment where reschedule_request_id=?", Integer.class, id)).isZero();
        mvc.perform(paymentProof(id)).andExpect(status().isOk());
        assertProofRecipients(owner.getId(), staff.getId());
        Long payment=jdbc.queryForObject("select id from payment where reschedule_request_id=?",Long.class,id);
        mvc.perform(post("/api/staff/reschedule-payments/"+payment+"/request-resubmission").header("Authorization",token(owner))
                .header("X-Location-Id",location.getId()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"reason\":\"Transfer delayed\",\"playerAtFault\":false,\"receivedAmount\":5000}")).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("select status from payment where id=?",String.class,payment)).isEqualTo("RESUBMIT_REQUESTED");
        assertThat(bookingStatus()).isEqualTo("CONFIRMED");
        String paymentPath = "/api/reschedule-requests/" + id + "/payment";
        mvc.perform(get(paymentPath).header("Authorization", token(player)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(payment))
                .andExpect(jsonPath("$.data.status").value("RESUBMIT_REQUESTED"))
                .andExpect(jsonPath("$.data.resubmitReason").value("Transfer delayed"))
                .andExpect(jsonPath("$.data.receivedAmount").value(5000))
                .andExpect(jsonPath("$.data.remainingAmount").value(15000));
        mvc.perform(get("/api/reschedule-requests/" + id + "/payment-instructions")
                .header("Authorization", token(player))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.amountDue").value(15000));
        mvc.perform(get(paymentPath).header("Authorization", token(other))).andExpect(status().isForbidden());
        var proof=new org.springframework.mock.web.MockMultipartFile("proof","receipt.png","image/png",new byte[]{1,2});
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart("/api/reschedule-payments/"+payment+"/resubmit")
                .file(proof).header("Authorization",token(player))).andExpect(status().isOk());
        assertProofRecipients(owner.getId(), owner.getId(), staff.getId(), staff.getId());
        Long proofId=jdbc.queryForObject("select max(id) from payment_proof where payment_id=?",Long.class,payment);
        String image="/api/payments/"+payment+"/proofs/"+proofId+"/image";
        mvc.perform(get(image).header("Authorization",token(player))).andExpect(status().isOk());
        mvc.perform(get(image).header("Authorization",token(other))).andExpect(status().isForbidden());
        mvc.perform(post("/api/staff/reschedule-payments/"+payment+"/confirm").header("Authorization",token(owner)).header("X-Location-Id",location.getId()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("APPROVED"));
        assertThat(jdbc.queryForList(
                "select recipient_id from notification where type='VENUE_RESCHEDULE_APPROVED' and ref_type='BOOKING' and ref_id=?",
                Long.class, booking.getId()))
                .containsExactlyInAnyOrder(owner.getId(), staff.getId())
                .doesNotContain(disabledStaff.getId());
    }

    @Test void surchargeQueueAndDetailsExposeBookingReconciliationFields() throws Exception {
        Account staff = createStaff(AccountStatus.ACTIVE);
        Long id = create(660);
        mvc.perform(paymentProof(id)).andExpect(status().isOk());
        Long payment = jdbc.queryForObject("select id from payment where reschedule_request_id=?", Long.class, id);
        mvc.perform(get("/api/staff/reschedule-payments").header("Authorization",token(staff)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].bookingCode").value(booking.getBookingCode()));
        mvc.perform(get("/api/staff/reschedule-payments/"+payment).header("Authorization",token(staff)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.bookingCode").value(booking.getBookingCode()))
                .andExpect(jsonPath("$.data.customerName").value(player.getFullName()))
                .andExpect(jsonPath("$.data.customerPhone").value(player.getPhone()))
                .andExpect(jsonPath("$.data.courtName").isNotEmpty())
                .andExpect(jsonPath("$.data.startTime").value("10:00"))
                .andExpect(jsonPath("$.data.endTime").value("11:00"))
                .andExpect(jsonPath("$.data.transferContent").value(booking.getBookingCode()+" DL"+id));
        mvc.perform(get("/api/staff/reschedule-payments/"+payment).header("Authorization",token(other)))
                .andExpect(status().isForbidden());
    }

    private Account createStaff(AccountStatus status) {
        Account staff = accounts.saveAndFlush(Account.builder()
                .username("staff" + UUID.randomUUID().toString().substring(0, 8))
                .fullName("Staff Test").passwordHash("test-unused").role(Role.STAFF)
                .locationId(location.getId()).status(status).build());
        staffIds.add(staff.getId());
        return staff;
    }

    private void assertProofRecipients(Long... recipients) {
        assertThat(jdbc.queryForList(
                """
                select n.recipient_id from notification n join payment p on p.id = n.ref_id
                where n.type='RESCHEDULE_PROOF_SUBMITTED' and n.ref_type='RESCHEDULE_PAYMENT'
                  and p.reschedule_request_id is not null and p.location_id=?""",
                Long.class, location.getId())).containsExactlyInAnyOrder(recipients);
    }
    @Test
    void longerRescheduleChargesFullPriceDifferenceAndAppliesAfterConfirmation() throws Exception {
        String path="/api/bookings/"+booking.getId()+"/reschedule-requests";
        mvc.perform(post(path+"/preview").header("Authorization",token(player))
                .contentType(MediaType.APPLICATION_JSON).content(slot(690)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.newListAmount").value(180000))
                .andExpect(jsonPath("$.data.extraAmount").value(80000));
        Long requestId = create(690);
        LocalDate targetDate = LocalDate.now().plusDays(3);
        assertThat(active(booking.getPlayDate())).isEqualTo(2);
        assertThat(active(targetDate)).isEqualTo(3);
        mvc.perform(paymentProof(requestId)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("AWAITING_CONFIRMATION"));
        Long paymentId = jdbc.queryForObject("select id from payment where reschedule_request_id=?", Long.class, requestId);
        assertThat(jdbc.queryForObject("select amount_due from payment where id=?", BigDecimal.class, paymentId))
                .isEqualByComparingTo("80000");
        assertThat(active(booking.getPlayDate())).isEqualTo(2);
        mvc.perform(post("/api/staff/reschedule-payments/" + paymentId + "/confirm")
                .header("Authorization", token(owner)).header("X-Location-Id", location.getId()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("APPROVED"));
        assertThat(active(booking.getPlayDate())).isZero();
        assertThat(active(targetDate)).isEqualTo(3);
        assertThat(jdbc.queryForObject("select end_minute from booking where id=?", Integer.class, booking.getId()))
                .isEqualTo(690);
    }

    @Test
    void onlyBookingPlayerCanReadRescheduleDeadline() throws Exception {
        String path = "/api/bookings/" + booking.getId() + "/reschedule-deadline";
        mvc.perform(get(path).header("Authorization", token(player)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").isString());
        mvc.perform(get(path).header("Authorization", token(other))).andExpect(status().isForbidden());
    }

    @Test
    void ownerListsCancellableBookingsForSelectedVenueAndDay() throws Exception {
        String path = "/api/owner/bookings/cancellable";
        mvc.perform(get(path).param("playDate", booking.getPlayDate().toString())
                .header("Authorization", token(owner)).header("X-Location-Id", location.getId()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].id").value(booking.getId()));
        mvc.perform(get(path).param("playDate", booking.getPlayDate().plusDays(1).toString())
                .header("Authorization", token(owner)).header("X-Location-Id", location.getId()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").isEmpty());
        mvc.perform(get(path).param("playDate", booking.getPlayDate().toString())
                .header("Authorization", token(player))).andExpect(status().isForbidden());
    }

    @Autowired WebApplicationContext context;
    @Autowired EntityManager em;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager manager;
    @Autowired AccountRepository accounts;
    @Autowired LocationRepository locations;
    @Autowired JwtTokenProvider jwt;
    @Autowired ObjectMapper json;
    @Autowired RescheduleService reschedules;
    @Autowired PackageService packages;
    @Autowired CancellationService cancellations;
    @Autowired com.sep490.bms.service.payment.PaymentService payments;
    @Autowired com.sep490.bms.service.location.CourtManagementService courts;
    MockMvc mvc; TransactionTemplate tx;
    Account owner,player,other; Location location; Long court; Booking booking;
    final List<Long> accountIds=new ArrayList<>();
    final List<Long> staffIds = new ArrayList<>();

    @Test
    void ownerQrUploadIsImmediatelyAvailableOnPlayerPaymentPage() throws Exception {
        byte[] image = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jX6sAAAAASUVORK5CYII=");
        jdbc.update("update booking set status='HOLDING',hold_expires_at=? where id=?",
                LocalDateTime.now().plusMinutes(10), booking.getId());
        var upload = mvc.perform(multipart("/api/owner/locations/" + location.getId() + "/qr")
                .file(new org.springframework.mock.web.MockMultipartFile("image", "owner-qr.png", "image/png", image))
                .header("Authorization", token(owner)).header("X-Location-Id", location.getId()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").isString()).andReturn();
        String path = json.readTree(upload.getResponse().getContentAsString()).at("/data").asText();
        assertThat(path).startsWith("location-qr/");
        assertThat(jdbc.queryForObject("select qr_image_path from location where id=?", String.class, location.getId())).isEqualTo(path);
        mvc.perform(get("/api/owner/locations/" + location.getId() + "/qr")
                .header("Authorization", token(owner)).header("X-Location-Id", location.getId()))
                .andExpect(status().isOk()).andExpect(content().contentType("image/png")).andExpect(content().bytes(image));
        String qr = "/api/bookings/" + booking.getId() + "/payment-instructions/qr";
        mvc.perform(get("/api/bookings/" + booking.getId() + "/payment-instructions").header("Authorization", token(player)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.qrImageUrl").value(qr));
        mvc.perform(get(qr).header("Authorization", token(player)))
                .andExpect(status().isOk()).andExpect(content().contentType("image/png")).andExpect(content().bytes(image));
        mvc.perform(get(qr).header("Authorization", token(other))).andExpect(status().isForbidden());
        mvc.perform(get(qr)).andExpect(status().isUnauthorized());
    }

    /** Real SQL Server transactions; wait until the second session is blocked by the first venue lock. */
    @ParameterizedTest
    @CsvSource({"true,false", "false,false", "true,true", "false,true"})
    void sqlCourtSuspensionAndPaymentExpirySerialize(boolean ownerFirst, boolean isPackage) throws Exception {
        Long paymentId = jdbc.queryForObject("select id from payment where booking_id=?", Long.class, booking.getId());
        jdbc.update("update booking set status='AWAITING_CONFIRMATION' where id=?", booking.getId());
        jdbc.update("update booking set points_used=2,point_discount=1000,voucher_discount=9000 where id=?", booking.getId());
        jdbc.update("update payment set status='AWAITING_CONFIRMATION',received_amount=null,confirmed_by=null,confirmed_at=null,receipt_no=null,submitted_at=? where id=?",
                LocalDateTime.now().minusMinutes(2), paymentId);
        if (isPackage) {
            Long packageId = tx.execute(s -> {
                BookingPackage pkg = BookingPackage.builder().locationId(location.getId()).playerId(player.getId())
                        .packageType(PackageType.DAY).startDate(booking.getPlayDate()).endDate(booking.getPlayDate())
                        .listAmount(booking.getListAmount()).voucherDiscount(new BigDecimal("9000"))
                        .pointsUsed(2).pointDiscount(new BigDecimal("1000"))
                        .finalAmount(booking.getFinalAmount()).status(BookingStatus.AWAITING_CONFIRMATION).build();
                em.persist(pkg); em.flush(); return pkg.getId();
            });
            jdbc.update("update booking set booking_type='SESSION',package_id=? where id=?", packageId, booking.getId());
            jdbc.update("update payment set booking_id=null,package_id=? where id=?", packageId, paymentId);
        }
        tx.executeWithoutResult(s -> {
            var wallet = com.sep490.bms.entity.promotion.PlayerLocationBalance.builder()
                    .playerId(player.getId()).locationId(location.getId()).pointBalance(8).build();
            em.persist(wallet); em.flush();
            Long pkg = jdbc.queryForObject("select package_id from payment where id=?", Long.class, paymentId);
            em.persist(com.sep490.bms.entity.promotion.PointTransaction.builder().balanceId(wallet.getId())
                    .bookingId(isPackage ? null : booking.getId()).packageId(pkg).type(PointTransactionType.REDEEM)
                    .points(-2).balanceAfter(8).reason("Concurrency test redemption").build());
        });
        UserPrincipal actor = UserPrincipal.builder().id(owner.getId()).role(Role.OWNER).build();
        java.util.function.Supplier<Boolean> suspend = () -> !courts.update(actor, court,
                com.sep490.bms.dto.location.UpdateCourtRequest.builder().isActive(false).build()).getActive();
        LocalDateTime end = booking.getPlayDate().atStartOfDay().plusMinutes(booking.getEndMinute());
        java.util.function.Supplier<Boolean> expire = () -> isPackage
                ? payments.expirePackagePayment(paymentId, end) : payments.expireBookingPayment(paymentId, end);
        CountDownLatch firstLocked = new CountDownLatch(1), releaseFirst = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicInteger firstSession = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger secondSession = new java.util.concurrent.atomic.AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Boolean> first = pool.submit(() -> tx.execute(s -> {
                jdbc.execute("SET LOCK_TIMEOUT 10000");
                try {
                    locations.findByIdForUpdate(location.getId()).orElseThrow();
                    firstSession.set(jdbc.queryForObject("select @@SPID", Integer.class));
                    firstLocked.countDown();
                    try {
                        if (!releaseFirst.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Test venue wait timed out");
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt(); throw new IllegalStateException(e);
                    }
                    return (ownerFirst ? suspend : expire).get();
                } finally { jdbc.execute("SET LOCK_TIMEOUT -1"); }
            }));
            assertThat(firstLocked.await(5, TimeUnit.SECONDS)).isTrue();
            Future<Boolean> second = pool.submit(() -> tx.execute(s -> {
                jdbc.execute("SET LOCK_TIMEOUT 10000");
                try {
                    secondSession.set(jdbc.queryForObject("select @@SPID", Integer.class));
                    return (ownerFirst ? expire : suspend).get();
                } finally { jdbc.execute("SET LOCK_TIMEOUT -1"); }
            }));
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            boolean blocked = false;
            while (System.nanoTime() < until && !blocked) {
                blocked = jdbc.queryForObject("select count(*) from sys.dm_exec_requests where session_id=? and blocking_session_id=?",
                        Integer.class, secondSession.get(), firstSession.get()) > 0;
                if (!blocked) Thread.sleep(20);
            }
            assertThat(blocked).as("second SQL session must wait for the first transaction").isTrue();
            releaseFirst.countDown();
            assertThat(first.get(15, TimeUnit.SECONDS)).isTrue();
            assertThat(second.get(15, TimeUnit.SECONDS)).isEqualTo(!ownerFirst);
            assertThat(bookingStatus()).isEqualTo(ownerFirst ? "CANCELLED_BY_FACILITY" : "PAYMENT_REJECTED");
            assertThat(jdbc.queryForObject("select status from payment where id=?", String.class, paymentId)).isEqualTo("REJECTED");
            assertThat(jdbc.queryForObject("select count(*) from booking_slot where booking_id=? and is_active=1", Integer.class, booking.getId())).isZero();
            assertThat(jdbc.queryForObject("select point_balance from player_location_balance where player_id=? and location_id=?",
                    Integer.class, player.getId(), location.getId())).isEqualTo(10);
            assertThat(jdbc.queryForObject("select count(*) from point_transaction p join player_location_balance b on b.id=p.balance_id where b.location_id=? and p.type='RETURN'",
                    Integer.class, location.getId())).isEqualTo(1);
            assertThat(expire.get()).isFalse();
        } finally {
            releaseFirst.countDown(); pool.shutdownNow();
            assertThat(pool.awaitTermination(15, TimeUnit.SECONDS)).isTrue();
        }
    }

    @BeforeEach void setup() throws Exception {
        try(var c=Objects.requireNonNull(jdbc.getDataSource()).getConnection()) {
            if(!"BMS_Test".equalsIgnoreCase(c.getCatalog())) throw new IllegalStateException("Fixtures require BMS_Test");
        }
        mvc=MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build(); tx=new TransactionTemplate(manager);
        owner=account(Role.OWNER);player=account(Role.PLAYER);other=account(Role.PLAYER);
        location=locations.saveAndFlush(Location.builder().ownerId(owner.getId()).name("Booking change test").address("Test")
                .contactPhone("0987654321").latitude(BigDecimal.ONE).longitude(BigDecimal.ONE)
                .bankName("Test Bank").bankAccountNo("123456").bankAccountHolder("Owner").qrImagePath("test-qr.png").build());
        tx.executeWithoutResult(s->{
            Court c=Court.builder().locationId(location.getId()).name("Test court").active(true).build();em.persist(c);em.flush();court=c.getId();
            for(int day=1;day<=7;day++) em.persist(OpeningHour.builder().locationId(location.getId()).dayOfWeek(day).openMinute(0).closeMinute(1440).build());
            em.persist(PriceRule.builder().courtId(court).startMinute(0).endMinute(1440).pricePerSlot(new BigDecimal("60000"))
                    .applyDays("1111111").validFrom(LocalDate.now()).validTo(LocalDate.now().plusMonths(13)).build());
            booking=Booking.builder().bookingCode("C"+UUID.randomUUID().toString().substring(0,12)).bookingType(BookingType.SINGLE)
                    .locationId(location.getId()).courtId(court).playerId(player.getId()).playDate(LocalDate.now().plusDays(2)).startMinute(600).endMinute(660)
                    .listAmount(new BigDecimal("100000")).finalAmount(new BigDecimal("90000")).voucherDiscount(new BigDecimal("10000"))
                    .status(BookingStatus.CONFIRMED).createdAt(LocalDateTime.now().minusDays(1)).build();em.persist(booking);em.flush();
            for(int m=600;m<660;m+=30) em.persist(BookingSlot.builder().bookingId(booking.getId()).courtId(court).slotDate(booking.getPlayDate()).slotStartMinute(m).price(new BigDecimal("50000")).build());
            em.persist(Payment.builder().locationId(location.getId()).bookingId(booking.getId()).amountDue(booking.getFinalAmount()).receivedAmount(booking.getFinalAmount())
                    .status(PaymentStatus.CONFIRMED).confirmedBy(owner.getId()).confirmedAt(LocalDateTime.now().minusHours(1)).build());
        });
    }
    Account account(Role role) {
        String suffix=UUID.randomUUID().toString().replace("-","").substring(0,12);
        Account a=accounts.saveAndFlush(Account.builder().username("c"+suffix).email(suffix+"@example.com")
                .phone("0"+String.format("%09d",Math.floorMod(UUID.randomUUID().getMostSignificantBits(),1000000000L)))
                .passwordHash("test-unused").fullName("Booking Test").role(role).status(AccountStatus.ACTIVE).build());accountIds.add(a.getId());return a;
    }
    String token(Account a) {return "Bearer "+jwt.generateToken(a);}
    String slot(int end) throws Exception { return json.writeValueAsString(new ReschedulePreviewRequest(court,LocalDate.now().plusDays(3),600,end)); }
    Long create(int end) throws Exception {
        var r=mvc.perform(post("/api/bookings/"+booking.getId()+"/reschedule-requests").header("Authorization",token(player))
                .contentType(MediaType.APPLICATION_JSON).content(slot(end))).andExpect(status().isCreated()).andReturn();
        return json.readTree(r.getResponse().getContentAsString()).at("/data/id").asLong();
    }
    private org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder paymentProof(Long id) {
        var proof = new org.springframework.mock.web.MockMultipartFile("proof", "receipt.png", "image/png", new byte[]{1, 2});
        var request = multipart("/api/reschedule-requests/" + id + "/payments").file(proof);
        request.header("Authorization", token(player));
        return request;
    }

    Long mark() throws Exception {
        var r=mvc.perform(post("/api/owner/bookings/"+booking.getId()+"/cancel").header("Authorization",token(owner)).header("X-Location-Id",location.getId())
                .contentType(MediaType.APPLICATION_JSON).content("{\"cause\":\"OWNER_CANCELLED\",\"reason\":\"Facility unavailable\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("PENDING")).andReturn();
        return json.readTree(r.getResponse().getContentAsString()).at("/data/id").asLong();
    }
    void choice(Long id,String value) throws Exception {
        mvc.perform(post("/api/affected-bookings/"+id+"/submit-choice").header("Authorization",token(player))
                .contentType(MediaType.APPLICATION_JSON).content("{\"choice\":\""+value+"\"}")).andExpect(status().isOk());
    }
    int active(LocalDate date) {return jdbc.queryForObject("select count(*) from booking_slot where booking_id=? and is_active=1 and slot_date=?",Integer.class,booking.getId(),java.sql.Date.valueOf(date));}
    String bookingStatus() {return jdbc.queryForObject("select status from booking where id=?",String.class,booking.getId());}

    @AfterEach void cleanup() {
        if(location!=null) {
            Long id=location.getId();
            jdbc.update("delete from notification where recipient_id in (?,?,?)",owner.getId(),player.getId(),other.getId());
            for (Long staffId : staffIds) {
                jdbc.update("delete from notification where recipient_id=?", staffId);
                accounts.deleteById(staffId);
            }
            staffIds.clear();
            jdbc.update("delete from refund_request where location_id=?",id);
            jdbc.update("delete from match_join_request where match_id in (select m.id from [match] m join booking b on b.id=m.booking_id where b.location_id=?)",id);
            jdbc.update("delete from [match] where booking_id in (select id from booking where location_id=?)",id);
            jdbc.update("delete from loyalty_accrual where balance_id in (select id from player_location_balance where location_id=?)",id);
            jdbc.update("delete from point_transaction where balance_id in (select id from player_location_balance where location_id=?)",id);
            jdbc.update("delete from player_location_balance where location_id=?",id);
            jdbc.update("delete from payment_proof where payment_id in (select id from payment where location_id=?)",id);
            jdbc.update("delete from payment where location_id=?",id);
            jdbc.update("delete from booking_slot where booking_id in (select id from booking where location_id=?)",id);
            jdbc.update("delete from affected_booking where booking_id in (select id from booking where location_id=?)",id);
            jdbc.update("delete from reschedule_request where booking_id in (select id from booking where location_id=?)",id);
            jdbc.update("delete from booking where location_id=?",id);
            jdbc.update("delete from booking_package where location_id=?",id);
            jdbc.update("delete from maintenance where court_id in (select id from court where location_id=?)",id);
            jdbc.update("delete from price_rule where court_id in (select id from court where location_id=?)",id);
            jdbc.update("delete from opening_hour where location_id=?",id);
            jdbc.update("delete from court where location_id=?",id);locations.deleteById(id);
        }
        for(Long id:accountIds) accounts.deleteById(id);accountIds.clear();
    }
    @Test void unpaidDayOrderExpiresAndRestoresPointsWithoutPlayerCancellation() throws Exception {
        jdbc.update("insert into player_location_balance (player_id, location_id, point_balance, total_paid) values (?, ?, 10, 0)",
                player.getId(), location.getId());
        LocalDate date = LocalDate.now().plusDays(3);
        var order = new com.sep490.bms.dto.booking.BookingOrderRequest(date, List.of(
                new com.sep490.bms.dto.booking.BookingOrderRequest.Range(court, 600, 630),
                new com.sep490.bms.dto.booking.BookingOrderRequest.Range(court, 660, 720)), null, null, 2, null, null);
        var created = mvc.perform(post("/api/booking-orders").header("Authorization", token(player))
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(order)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.sessions[0].bookedHalfHours").value(1))
                .andExpect(jsonPath("$.data.sessions[1].bookedHalfHours").value(2))
                .andReturn();
        long orderId = json.readTree(created.getResponse().getContentAsString()).at("/data/id").asLong();
        mvc.perform(get("/api/me/booking-packages").header("Authorization", token(player)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content[0].daySessions[0].courtName").value("Test court"))
                .andExpect(jsonPath("$.data.content[0].daySessions[1].endTime").value("12:00"));
        String cancel = "/api/booking-orders/" + orderId + "/cancel";
        mvc.perform(post(cancel).header("Authorization", token(player))).andExpect(status().isNotFound());
        assertThat(jdbc.queryForList("select status from booking where package_id=?", String.class, orderId))
                .containsExactly("HOLDING", "HOLDING");
        assertThat(packages.expireHold(orderId, LocalDateTime.now().plusMinutes(11))).isTrue();
        assertThat(jdbc.queryForList("select status from booking where package_id=?", String.class, orderId))
                .containsExactly("EXPIRED", "EXPIRED");
        assertThat(jdbc.queryForObject("""
                select count(*) from booking_slot s join booking b on b.id=s.booking_id
                where b.package_id=? and s.is_active=1
                """, Integer.class, orderId)).isZero();
        assertThat(jdbc.queryForObject("select point_balance from player_location_balance where location_id=?",
                Integer.class, location.getId())).isEqualTo(10);
        assertThat(jdbc.queryForObject("select count(*) from point_transaction where package_id=? and type='RETURN'",
                Integer.class, orderId)).isEqualTo(1);
        assertThat(packages.expireHold(orderId, LocalDateTime.now().plusMinutes(11))).isFalse();
    }

    @Test void previewUsesStoredListPriceAndDoesNotHoldSlots() throws Exception {
        mvc.perform(post("/api/bookings/"+booking.getId()+"/reschedule-requests/preview").header("Authorization",token(player))
                .contentType(MediaType.APPLICATION_JSON).content(slot(660))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.oldListAmount").value(100000)).andExpect(jsonPath("$.data.newListAmount").value(120000))
                .andExpect(jsonPath("$.data.amountPaid").value(90000)).andExpect(jsonPath("$.data.extraAmount").value(20000));
        assertThat(active(LocalDate.now().plusDays(3))).isZero();
    }
    @Test void cheaperMovePreservesFinancialSnapshotAndCode() throws Exception {
        Long id=create(630);
        mvc.perform(get("/api/reschedule-requests/"+id).header("Authorization",token(player))).andExpect(jsonPath("$.data.status").value("APPROVED"));
        assertThat(active(booking.getPlayDate())).isZero();assertThat(active(LocalDate.now().plusDays(3))).isEqualTo(1);
        assertThat(jdbc.queryForObject("select final_amount from booking where id=?",BigDecimal.class,booking.getId())).isEqualByComparingTo("90000");
        assertThat(jdbc.queryForObject("select booking_code from booking where id=?",String.class,booking.getId())).isEqualTo(booking.getBookingCode());
    }
    @Test void extraPaymentHoldsBothThenConfirmsAndEarnsPoints() throws Exception {
        String detail="/api/bookings/"+booking.getId();
        mvc.perform(get(detail).header("Authorization",token(player)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.reschedule.canReschedule").value(true));
        Long id=create(660);assertThat(active(booking.getPlayDate())).isEqualTo(2);assertThat(active(LocalDate.now().plusDays(3))).isEqualTo(2);
        mvc.perform(get(detail).header("Authorization",token(player)))
                .andExpect(jsonPath("$.data.reschedule.canReschedule").value(false))
                .andExpect(jsonPath("$.data.reschedule.pendingRequestId").value(id));
        mvc.perform(paymentProof(id)).andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("AWAITING_CONFIRMATION"));
        Long pay=jdbc.queryForObject("select id from payment where reschedule_request_id=?",Long.class,id);
        // UC18–19 retain Minh's booking contract; UC21 uses its own routes and payment type.
        Long originalPay=jdbc.queryForObject("select id from payment where booking_id=?",Long.class,booking.getId());
        mvc.perform(get("/api/payments/"+originalPay).header("Authorization",token(player)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.id").value(originalPay));
        mvc.perform(get("/api/payments/"+pay).header("Authorization",token(player))).andExpect(status().isNotFound());
        mvc.perform(get("/api/reschedule-payments/"+originalPay).header("Authorization",token(player))).andExpect(status().isNotFound());
        mvc.perform(get("/api/reschedule-payments/"+pay).header("Authorization",token(player)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.payment.id").value(pay));
        mvc.perform(get("/api/staff/reschedule-payments?status=AWAITING_CONFIRMATION").header("Authorization",token(owner)).header("X-Location-Id",location.getId()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data[0].id").value(pay));
        mvc.perform(get("/api/staff/reschedule-payments/"+pay).header("Authorization",token(owner)).header("X-Location-Id",location.getId()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.payment.amountDue").value(20000));
        mvc.perform(get("/api/reschedule-payments/"+pay).header("Authorization",token(other))).andExpect(status().isForbidden());
        mvc.perform(post("/api/staff/reschedule-payments/"+pay+"/confirm").header("Authorization",token(owner)).header("X-Location-Id",location.getId()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("APPROVED"));
        mvc.perform(get("/api/reschedule-requests/"+id+"/payment").header("Authorization",token(player)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.receiptNo").isNotEmpty());
        mvc.perform(get(detail).header("Authorization",token(player)))
                .andExpect(jsonPath("$.data.reschedule.canReschedule").value(false))
                .andExpect(jsonPath("$.data.reschedule.pendingRequestId").doesNotExist());
        assertThat(active(booking.getPlayDate())).isZero();
        assertThat(jdbc.queryForObject("select point_balance from player_location_balance where location_id=?",Integer.class,location.getId())).isEqualTo(2);
        mvc.perform(post("/api/staff/reschedule-payments/"+pay+"/confirm").header("Authorization",token(owner)).header("X-Location-Id",location.getId())).andExpect(status().isConflict());
    }
    @Test void rejectionReleasesOnlyNewSlots() throws Exception {
        Long id=create(660);mvc.perform(paymentProof(id)).andExpect(status().isOk());
        Long pay=jdbc.queryForObject("select id from payment where reschedule_request_id=?",Long.class,id);
        mvc.perform(post("/api/staff/reschedule-payments/"+pay+"/reject").header("Authorization",token(owner)).header("X-Location-Id",location.getId())
                .contentType(MediaType.APPLICATION_JSON).content("{\"reason\":\"Money not received\"}")).andExpect(status().isOk());
        assertThat(active(booking.getPlayDate())).isEqualTo(2);assertThat(active(LocalDate.now().plusDays(3))).isZero();
        assertThat(bookingStatus()).isEqualTo("CONFIRMED");
    }
    @Test void unpaidHoldExpiresAndDoesNotConsumeSuccessfulChange() throws Exception {
        Long id=create(660);jdbc.update("update reschedule_request set hold_expires_at=? where id=?",LocalDateTime.now().minusMinutes(1),id);
        reschedules.expireRequest(id);reschedules.expireRequest(id);
        assertThat(active(booking.getPlayDate())).isEqualTo(2);assertThat(active(LocalDate.now().plusDays(3))).isZero();
        assertThat(jdbc.queryForObject("select reschedule_count from booking where id=?",Integer.class,booking.getId())).isZero();
    }
    @Test void approvalDeadlineExpiresSubmittedPayment() throws Exception {
        Long id=create(660);mvc.perform(paymentProof(id)).andExpect(status().isOk());
        jdbc.update("update reschedule_request set approve_deadline=? where id=?",LocalDateTime.now().minusMinutes(1),id);reschedules.expireRequest(id);
        assertThat(jdbc.queryForObject("select status from payment where reschedule_request_id=?",String.class,id)).isEqualTo("REJECTED");
        assertThat(active(booking.getPlayDate())).isEqualTo(2);
    }
    @Test void playerCannotCancelConfirmedBooking() throws Exception {
        int activeSlots = active(booking.getPlayDate());
        mvc.perform(post("/api/bookings/" + booking.getId() + "/cancel")
                .header("Authorization", token(player))).andExpect(status().isNotFound());
        assertThat(bookingStatus()).isEqualTo("CONFIRMED");
        assertThat(active(booking.getPlayDate())).isEqualTo(activeSlots);
        assertThat(jdbc.queryForObject("select count(*) from refund_request where booking_id=?", Integer.class,
                booking.getId())).isZero();
    }
    @Test void affectedRefundAndManualRecordAreAtomicAndScoped() throws Exception {
        Long id=mark();assertThat(bookingStatus()).isEqualTo("CONFIRMED");choice(id,"REFUND");
        assertThat(bookingStatus()).isEqualTo("CANCELLED_BY_FACILITY");
        Long refund=jdbc.queryForObject("select id from refund_request where affected_booking_id=?",Long.class,id);
        String url="/api/owner/refunds/"+refund+"/record";
        mvc.perform(get("/api/owner/refunds/" + refund).header("Authorization", token(owner)).header("X-Location-Id", location.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.bookingCode").value(booking.getBookingCode()))
                .andExpect(jsonPath("$.data.remainingRefundableAmount").value(90000));
        mvc.perform(post(url).header("Authorization",token(owner)).header("X-Location-Id",location.getId()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":90001,\"refundDate\":\""+LocalDate.now()+"\",\"reason\":\"Too much\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.code").value("MSG70"))
                .andExpect(jsonPath("$.errors.amount").isString());
        mvc.perform(post(url).header("Authorization",token(owner)).header("X-Location-Id",location.getId()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":80000,\"refundDate\":\""+LocalDate.now()+"\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.code").value("MSG71"))
                .andExpect(jsonPath("$.errors.reason").isString());
        String body="{\"amount\":90000,\"refundDate\":\""+LocalDate.now()+"\"}";
        mvc.perform(post(url).header("Authorization",token(owner)).header("X-Location-Id",location.getId()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("REFUNDED"))
                .andExpect(jsonPath("$.message").value("Đã ghi nhận hoàn tiền cho đặt sân " + booking.getBookingCode() + ". (MSG72)"));
        mvc.perform(post(url).header("Authorization",token(owner)).header("X-Location-Id",location.getId()).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isConflict());
        mvc.perform(get("/api/owner/refunds?status=REFUNDED").header("Authorization",token(owner)).header("X-Location-Id",location.getId()))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].bookingCode").value(booking.getBookingCode()))
                .andExpect(jsonPath("$.data[0].originalPaymentDate").isString());
    }
    @Test void compensationIsIdempotentAndIncludesExtraPayments() throws Exception {
        Long request=create(660);
        mvc.perform(paymentProof(request)).andExpect(status().isOk());
        Long payment=jdbc.queryForObject("select id from payment where reschedule_request_id=?",Long.class,request);
        mvc.perform(post("/api/staff/reschedule-payments/"+payment+"/confirm").header("Authorization",token(owner)).header("X-Location-Id",location.getId())).andExpect(status().isOk());
        Long id=mark();choice(id,"POINTS");
        assertThat(jdbc.queryForObject("select compensation_points from affected_booking where id=?",Integer.class,id)).isEqualTo(220);
        mvc.perform(post("/api/affected-bookings/"+id+"/submit-choice").header("Authorization",token(player)).contentType(MediaType.APPLICATION_JSON).content("{\"choice\":\"POINTS\"}")).andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("select point_balance from player_location_balance where location_id=?",Integer.class,location.getId())).isEqualTo(222);
    }
    @Test void defaultCompensationAtStartCannotBeConvertedToRefund() throws Exception {
        Long id=mark();jdbc.update("update booking set play_date=?, start_minute=0,end_minute=30 where id=?",java.sql.Date.valueOf(LocalDate.now()),booking.getId());
        cancellations.defaultChoice(id);cancellations.defaultChoice(id);
        assertThat(jdbc.queryForObject("select is_default_choice from affected_booking where id=?",Boolean.class,id)).isTrue();
        mvc.perform(post("/api/affected-bookings/"+id+"/submit-choice").header("Authorization",token(player)).contentType(MediaType.APPLICATION_JSON).content("{\"choice\":\"REFUND\"}")).andExpect(status().isConflict());
    }
    @Test void freeMoveBypassesCountWithoutChargingMore() throws Exception {
        Long id=mark();jdbc.update("update booking set reschedule_count=1 where id=?",booking.getId());
        mvc.perform(post("/api/affected-bookings/"+id+"/submit-choice").header("Authorization",token(player)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"choice\":\"RESCHEDULE\",\"slot\":"+slot(690)+"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.reason").value("DURATION_EXCEEDED"));
        mvc.perform(post("/api/affected-bookings/"+id+"/submit-choice").header("Authorization",token(player)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"choice\":\"RESCHEDULE\",\"slot\":"+slot(660)+"}")).andExpect(status().isOk());
        assertThat(bookingStatus()).isEqualTo("CONFIRMED");assertThat(active(booking.getPlayDate())).isZero();
        assertThat(jdbc.queryForObject("select extra_amount from reschedule_request where booking_id=?",BigDecimal.class,booking.getId())).isEqualByComparingTo("0");
        assertThat(jdbc.queryForObject("select reschedule_count from booking where id=?",Integer.class,booking.getId())).isEqualTo(1);
    }
    @Test void cutoffAndMaxCountAreEnforced() throws Exception {
        tx.executeWithoutResult(s->{Booking b=em.find(Booking.class,booking.getId());b.setPlayDate(LocalDate.now().plusDays(1));b.setCreatedAt(LocalDateTime.now().minusDays(10));
            assertThat(reschedules.deadline(b)).isEqualTo(b.getPlayDate().atTime(4,0));});
        jdbc.update("update booking set reschedule_count=1 where id=?",booking.getId());
        mvc.perform(post("/api/bookings/"+booking.getId()+"/reschedule-requests/preview").header("Authorization",token(player)).contentType(MediaType.APPLICATION_JSON).content(slot(660))).andExpect(status().isConflict());
    }
    @Test void unavailableOutsideHorizonAndInvalidSlotsAreRejected() throws Exception {
        String base="/api/bookings/"+booking.getId()+"/reschedule-requests";
        LocalDate occupiedDate = occupyOtherBooking();
        mvc.perform(post(base).header("Authorization",token(player)).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(new ReschedulePreviewRequest(court,occupiedDate,600,660)))).andExpect(status().isConflict());
        mvc.perform(post(base).header("Authorization",token(player)).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(new ReschedulePreviewRequest(court,LocalDate.now().plusDays(31),600,660)))).andExpect(status().isBadRequest());
        mvc.perform(post(base).header("Authorization",token(player)).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(new ReschedulePreviewRequest(court,LocalDate.now().plusDays(3),601,660)))).andExpect(status().isBadRequest());
    }
    @Test void authenticationOwnershipAndChoiceValidation() throws Exception {
        String url="/api/bookings/"+booking.getId()+"/reschedule-requests";
        mvc.perform(get(url)).andExpect(status().isUnauthorized());
        mvc.perform(get(url).header("Authorization",token(owner))).andExpect(status().isForbidden());
        mvc.perform(get(url).header("Authorization",token(other))).andExpect(status().isForbidden());
        Long id=mark();mvc.perform(post("/api/affected-bookings/"+id+"/submit-choice").header("Authorization",token(player))
                .contentType(MediaType.APPLICATION_JSON).content("{\"choice\":\"RESCHEDULE\"}")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/owner/refunds").header("Authorization",token(player)).header("X-Location-Id",location.getId())).andExpect(status().isForbidden());
    }
    @Test void concurrentRescheduleCreatesOnlyOnePendingHold() throws Exception {
        String body=slot(660);String auth=token(player);var pool=Executors.newFixedThreadPool(2);var gate=new CountDownLatch(1);
        try {
            Callable<Integer> call=()->{gate.await();return mvc.perform(post("/api/bookings/"+booking.getId()+"/reschedule-requests").header("Authorization",auth)
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse().getStatus();};
            var first=pool.submit(call);var second=pool.submit(call);gate.countDown();
            assertThat(List.of(first.get(20,TimeUnit.SECONDS),second.get(20,TimeUnit.SECONDS))).containsExactlyInAnyOrder(201,409);
            assertThat(active(LocalDate.now().plusDays(3))).isEqualTo(2);
        } finally {pool.shutdownNow();}
    }
    @Test void maintenanceHookMarksOnlyIntersectingBookings() {
        tx.executeWithoutResult(s->{Maintenance m=Maintenance.builder().courtId(court).startAt(booking.getPlayDate().atTime(10,30))
                .endAt(booking.getPlayDate().atTime(12,0)).reason("Test maintenance").status(ApprovalStatus.APPROVED).requestedBy(owner.getId()).build();em.persist(m);em.flush();
            cancellations.maintenanceApproved(m,owner.getId());cancellations.maintenanceApproved(m,owner.getId());});
        assertThat(jdbc.queryForObject("select count(*) from affected_booking where booking_id=?",Integer.class,booking.getId())).isEqualTo(1);
        assertThat(bookingStatus()).isEqualTo("CONFIRMED");
    }
    @Test void confirmationRejectsTargetThatBecameUnavailable() throws Exception {
        Long id=create(660);mvc.perform(paymentProof(id)).andExpect(status().isOk());
        tx.executeWithoutResult(s->em.persist(Maintenance.builder().courtId(court).startAt(LocalDate.now().plusDays(3).atTime(10,0))
                .endAt(LocalDate.now().plusDays(3).atTime(11,0)).reason("New maintenance").status(ApprovalStatus.APPROVED).requestedBy(owner.getId()).build()));
        Long payment=jdbc.queryForObject("select id from payment where reschedule_request_id=?",Long.class,id);
        mvc.perform(post("/api/staff/reschedule-payments/"+payment+"/confirm").header("Authorization",token(owner)).header("X-Location-Id",location.getId()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("REJECTED"));
        assertThat(active(booking.getPlayDate())).isEqualTo(2);assertThat(active(LocalDate.now().plusDays(3))).isZero();
    }
    @Test void packageSessionMustStayWithinPackagePeriod() throws Exception {
        tx.executeWithoutResult(s->{BookingPackage pkg=BookingPackage.builder().locationId(location.getId()).playerId(player.getId()).packageType(PackageType.CUSTOM)
                .startDate(LocalDate.now()).endDate(LocalDate.now().plusMonths(2)).listAmount(new BigDecimal("200000")).finalAmount(new BigDecimal("180000"))
                .status(BookingStatus.CONFIRMED).build();em.persist(pkg);em.flush();
            Booking b=em.find(Booking.class,booking.getId());b.setBookingType(BookingType.SESSION);b.setPackageId(pkg.getId());
            Payment p=em.createQuery("select p from Payment p where p.bookingId=:b",Payment.class).setParameter("b",b.getId()).getSingleResult();
            p.setBookingId(null);p.setPackageId(pkg.getId());p.setAmountDue(pkg.getFinalAmount());p.setReceivedAmount(pkg.getFinalAmount());});
        String url="/api/bookings/"+booking.getId()+"/reschedule-requests/preview";
        mvc.perform(post(url).header("Authorization",token(player)).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(new ReschedulePreviewRequest(court,LocalDate.now().plusDays(40),600,660)))).andExpect(status().isOk());
        mvc.perform(post(url).header("Authorization",token(player)).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(new ReschedulePreviewRequest(court,LocalDate.now().plusMonths(3),600,660))))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.errors.code").value("MSG62"))
                .andExpect(jsonPath("$.errors.reason").value("OUTSIDE_PACKAGE"));
    }

    @Test void occupiedSlotAndExhaustedQuotaHaveDifferentCodes() throws Exception {
        String url="/api/bookings/"+booking.getId()+"/reschedule-requests/preview";
        var occupied = new ReschedulePreviewRequest(court,occupyOtherBooking(),600,660);
        mvc.perform(post(url).header("Authorization",token(player)).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(occupied))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.errors.code").value("MSG28")).andExpect(jsonPath("$.errors.reason").value("SLOT_TAKEN"));
        create(630);
        mvc.perform(post(url).header("Authorization",token(player)).contentType(MediaType.APPLICATION_JSON).content(slot(660)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.errors.code").value("MSG62"))
                .andExpect(jsonPath("$.errors.reason").value("LIMIT_REACHED"));
    }

    private LocalDate occupyOtherBooking() {
        LocalDate date = LocalDate.now().plusDays(4);
        tx.executeWithoutResult(status -> {
            Booking otherBooking = Booking.builder().bookingCode("O" + UUID.randomUUID().toString().substring(0, 12))
                    .bookingType(BookingType.SINGLE).locationId(location.getId()).courtId(court).playerId(other.getId())
                    .playDate(date).startMinute(600).endMinute(660).listAmount(new BigDecimal("120000"))
                    .finalAmount(new BigDecimal("120000")).status(BookingStatus.CONFIRMED).build();
            em.persist(otherBooking);
            em.flush();
            for (int minute = 600; minute < 660; minute += 30) {
                em.persist(BookingSlot.builder().bookingId(otherBooking.getId()).courtId(court).slotDate(date)
                        .slotStartMinute(minute).price(new BigDecimal("60000")).build());
            }
        });
        return date;
    }
    @Test void courtAndHoursApiChangesMarkAffectedBookings() throws Exception {
        mvc.perform(put("/api/owner/locations/"+location.getId()+"/opening-hours").header("Authorization",token(owner))
                .contentType(MediaType.APPLICATION_JSON).content("{\"hours\":[{\"dayOfWeek\":1,\"openMinute\":1200,\"closeMinute\":1260}]}")).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("select cause from affected_booking where booking_id=?",String.class,booking.getId())).isEqualTo("HOURS_CHANGED");
        mvc.perform(patch("/api/owner/courts/"+court).header("Authorization",token(owner)).header("X-Location-Id",location.getId())
                .contentType(MediaType.APPLICATION_JSON).content("{\"isActive\":false}")).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("select count(*) from affected_booking where booking_id=?",Integer.class,booking.getId())).isEqualTo(1);
    }
    @Test void concurrentRefundRecordHasOneWinnerAndRevenueUsesRefundDate() throws Exception {
        Long affected=mark();choice(affected,"REFUND");Long id=jdbc.queryForObject("select id from refund_request where affected_booking_id=?",Long.class,affected);
        String body="{\"amount\":90000,\"refundDate\":\""+LocalDate.now()+"\"}";String auth=token(owner);
        var pool=Executors.newFixedThreadPool(2);var gate=new CountDownLatch(1);
        try {
            Callable<Integer> call=()->{gate.await();return mvc.perform(post("/api/owner/refunds/"+id+"/record").header("Authorization",auth).header("X-Location-Id",location.getId())
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse().getStatus();};
            var first=pool.submit(call);var second=pool.submit(call);gate.countDown();
            assertThat(List.of(first.get(20,TimeUnit.SECONDS),second.get(20,TimeUnit.SECONDS))).containsExactlyInAnyOrder(200,409);
        } finally {pool.shutdownNow();}
        var reports=context.getBean(com.sep490.bms.repository.operation.OperationQueryRepository.class);
        assertThat(reports.sumRefunds(location.getId(),LocalDate.now(),LocalDate.now()).get(0).getAmount()).isEqualByComparingTo("90000");
        assertThat(reports.sumRefunds(location.getId(),LocalDate.now().minusDays(1),LocalDate.now().minusDays(1))).isEmpty();
    }
    @Test void cumulativeRefundsCannotExceedCollectedAmount() throws Exception {
        Long affected=mark();choice(affected,"REFUND");Long first=jdbc.queryForObject("select id from refund_request where affected_booking_id=?",Long.class,affected);
        String body="{\"amount\":80000,\"refundDate\":\""+LocalDate.now()+"\",\"reason\":\"Partial refund\"}";
        mvc.perform(post("/api/owner/refunds/"+first+"/record").header("Authorization",token(owner)).header("X-Location-Id",location.getId()).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk());
        Long second=tx.execute(s->{RefundRequest r=RefundRequest.builder().locationId(location.getId()).bookingId(booking.getId()).affectedBookingId(affected)
                .suggestedAmount(new BigDecimal("20000")).originalPaymentDate(LocalDate.now()).build();em.persist(r);em.flush();return r.getId();});
        mvc.perform(post("/api/owner/refunds/"+second+"/record").header("Authorization",token(owner)).header("X-Location-Id",location.getId()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"amount\":20000,\"refundDate\":\""+LocalDate.now()+"\"}")).andExpect(status().isBadRequest());
        Account outsider=account(Role.OWNER);
        mvc.perform(get("/api/owner/refunds/"+first).header("Authorization",token(outsider)).header("X-Location-Id",location.getId())).andExpect(status().isForbidden());
    }
}
