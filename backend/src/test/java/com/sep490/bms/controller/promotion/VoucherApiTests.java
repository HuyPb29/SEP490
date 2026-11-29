package com.sep490.bms.controller.promotion;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.web.context.WebApplicationContext;
import com.fasterxml.jackson.databind.*;
import com.sep490.bms.entity.account.Account;
import com.sep490.bms.entity.account.AccountStatus;
import com.sep490.bms.entity.account.Role;
import com.sep490.bms.entity.location.Location;
import com.sep490.bms.entity.enums.*;
import com.sep490.bms.entity.booking.Booking;
import com.sep490.bms.entity.location.Court;
import com.sep490.bms.entity.promotion.*;
import com.sep490.bms.dto.promotion.*;
import com.sep490.bms.repository.account.AccountRepository;
import com.sep490.bms.repository.location.LocationRepository;
import com.sep490.bms.repository.promotion.*;
import com.sep490.bms.security.*;
import com.sep490.bms.service.promotion.VoucherService;
import com.sep490.bms.exception.AppException;
import jakarta.persistence.EntityManager;

/**
 * Kiểm thử tích hợp vòng đời voucher, phạm vi địa điểm, cấp voucher riêng và giới hạn lượt dùng đồng thời.
 */
@SpringBootTest
class VoucherApiTests {
    @Autowired WebApplicationContext context;
    @Autowired ObjectMapper json;
    @Autowired AccountRepository accounts;
    @Autowired LocationRepository locations;
    @Autowired VoucherRepository vouchers;
    @Autowired VoucherUsageRepository usages;
    @Autowired VoucherGrantRepository grants;
    @Autowired JwtTokenProvider jwt;
    @Autowired VoucherService service;
    @Autowired PlatformTransactionManager manager;
    @Autowired EntityManager em;
    @Autowired JdbcTemplate jdbc;
    MockMvc mvc;
    TransactionTemplate tx;
    Account owner,admin,player,other;
    Location location;
    Long courtId;
    List<Long> accountIds=new ArrayList<>();
    String suffix=UUID.randomUUID().toString().substring(0,8);

    @BeforeEach void setup() {
        mvc=MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        tx=new TransactionTemplate(manager);
        owner=account(Role.OWNER); admin=account(Role.ADMIN); player=account(Role.PLAYER); other=account(Role.PLAYER);
        location=locations.saveAndFlush(Location.builder().ownerId(owner.getId()).name("Voucher test").address("Test address")
                .contactPhone("0987654321").latitude(BigDecimal.ONE).longitude(BigDecimal.ONE).build());
        courtId=tx.execute(s -> { Court c=Court.builder().locationId(location.getId()).name("Test court").active(true).build(); em.persist(c); em.flush(); return c.getId(); });
    }
    private Account account(Role role) {
        String id=UUID.randomUUID().toString().replace("-", "").substring(0,12);
        Account a=accounts.saveAndFlush(Account.builder().username("v"+id).email(id+"@example.com")
                .phone("0"+String.format("%09d",Math.floorMod((long)id.hashCode(),1000000000L)))
                .fullName("Voucher Test").passwordHash("test-only-unused-hash").role(role).status(AccountStatus.ACTIVE).build());
        accountIds.add(a.getId()); return a;
    }
    @AfterEach void cleanup() {
        if(location!=null) {
            Long id=location.getId();
            jdbc.update("DELETE FROM voucher_usage WHERE voucher_id IN (SELECT id FROM voucher WHERE location_id=?)",id);
            jdbc.update("DELETE FROM voucher_grant WHERE voucher_id IN (SELECT id FROM voucher WHERE location_id=?)",id);
            jdbc.update("DELETE FROM payment WHERE location_id=?",id);
            jdbc.update("DELETE FROM booking WHERE location_id=?",id);
            jdbc.update("DELETE FROM voucher WHERE location_id=?",id);
            jdbc.update("DELETE FROM court WHERE location_id=?",id);
            jdbc.update("DELETE FROM location WHERE id=?",id);
        }
        for(Long id:accountIds) accounts.deleteById(id);
    }
    private String token(Account a) { return "Bearer "+jwt.generateToken(a); }
    private VoucherWriteRequest write(String code,VoucherTargetGroup target) {
        return new VoucherWriteRequest(code,"Test voucher",target,DiscountType.AMOUNT,BigDecimal.valueOf(100),BigDecimal.valueOf(500),
                LocalDate.now().minusDays(1),LocalDate.now().plusDays(10),3,1,2,BigDecimal.valueOf(200));
    }
    private Voucher voucher(VoucherTargetGroup target) {
        return vouchers.saveAndFlush(Voucher.builder().locationId(location.getId()).code(target==VoucherTargetGroup.SPECIFIED?null:"V"+suffix)
                .name("Test voucher").source(VoucherSource.CAMPAIGN).targetGroup(target).discountType(DiscountType.AMOUNT)
                .discountValue(BigDecimal.valueOf(100)).minOrderAmount(BigDecimal.valueOf(500)).validFrom(LocalDate.now().minusDays(1))
                .validTo(LocalDate.now().plusDays(10)).status(VoucherStatus.PUBLISHED).maxTotalUses(1).maxUsesPerPlayer(1).budget(BigDecimal.valueOf(100)).build());
    }
    private Booking booking(Account a) {
        return tx.execute(s -> { Booking b=Booking.builder().bookingCode("V"+UUID.randomUUID().toString().substring(0,12))
                .locationId(location.getId()).courtId(courtId).playerId(a.getId()).bookingType(BookingType.SINGLE)
                .playDate(LocalDate.now().plusDays(1)).startMinute(600).endMinute(660).listAmount(BigDecimal.valueOf(1000))
                .finalAmount(BigDecimal.valueOf(1000)).holdExpiresAt(LocalDateTime.now().plusMinutes(10)).build(); em.persist(b); em.flush(); return b; });
    }
    @Test void ownerLifecycleRbacAndTenantScope() throws Exception {
        var created=mvc.perform(post("/api/owner/vouchers").header("Authorization",token(owner)).header("X-Location-Id",location.getId())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(write("SAVE"+suffix,VoucherTargetGroup.ALL_PLAYERS))))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.status").value("DRAFT")).andReturn();
        JsonNode node=json.readTree(created.getResponse().getContentAsString()).path("data"); long id=node.path("id").asLong();
        mvc.perform(get("/api/locations/"+location.getId()+"/vouchers")).andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(0));
        mvc.perform(patch("/api/owner/vouchers/"+id).header("Authorization",token(owner)).header("X-Location-Id",location.getId())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(new VoucherUpdateRequest(node.path("version").asInt(),write("SAVE"+suffix,VoucherTargetGroup.ALL_PLAYERS)))))
                .andExpect(status().isOk());
        mvc.perform(post("/api/owner/vouchers/"+id+"/publish").header("Authorization",token(owner)).header("X-Location-Id",location.getId())).andExpect(status().isOk());
        mvc.perform(patch("/api/owner/vouchers/"+id).header("Authorization",token(owner)).header("X-Location-Id",location.getId())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(new VoucherUpdateRequest(0,write("SAVE"+suffix,VoucherTargetGroup.ALL_PLAYERS)))))
                .andExpect(status().isConflict());
        mvc.perform(get("/api/locations/"+location.getId()+"/vouchers")).andExpect(jsonPath("$.data.totalElements").value(1));
        mvc.perform(get("/api/admin/vouchers").header("Authorization",token(admin))).andExpect(status().isNotFound());
        mvc.perform(post("/api/admin/vouchers/"+id+"/disable").header("Authorization",token(admin))).andExpect(status().isNotFound());
        mvc.perform(post("/api/owner/vouchers/"+id+"/stop").header("Authorization",token(admin))).andExpect(status().isForbidden());
        mvc.perform(post("/api/owner/vouchers/"+id+"/publish").header("Authorization",token(player))).andExpect(status().isForbidden());
        // Valid location header cannot authorize a voucher belonging to another facility.
        Voucher foreign=voucher(VoucherTargetGroup.ALL_PLAYERS);
        Location second=locations.saveAndFlush(Location.builder().ownerId(owner.getId()).name("Other").address("Other")
                .contactPhone("0987654321").latitude(BigDecimal.ONE).longitude(BigDecimal.ONE).build());
        try { mvc.perform(post("/api/owner/vouchers/"+foreign.getId()+"/stop").header("Authorization",token(owner)).header("X-Location-Id",second.getId())).andExpect(status().isForbidden()); }
        finally { locations.deleteById(second.getId()); }
        var selection = new VoucherSelection("SAVE"+suffix, null);
        Booking existing = booking(player);
        tx.executeWithoutResult(s -> service.consumeForBooking(existing.getId(), selection));
        for (int attempt=0; attempt<2; attempt++) {
            mvc.perform(post("/api/owner/vouchers/"+id+"/stop").header("Authorization",token(owner)).header("X-Location-Id",location.getId()))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("STOPPED"));
        }
        mvc.perform(post("/api/owner/vouchers/"+id+"/publish").header("Authorization",token(owner)).header("X-Location-Id",location.getId()))
                .andExpect(status().isConflict());
        mvc.perform(get("/api/locations/"+location.getId()+"/vouchers")).andExpect(jsonPath("$.data.content[?(@.id == "+id+")]").isEmpty());
        assertThatThrownBy(() -> service.check(UserPrincipal.create(other),
                new VoucherCheckRequest(location.getId(), BigDecimal.valueOf(1000), selection)))
                .isInstanceOf(AppException.class).hasMessageContaining("không khả dụng");
        assertThat(tx.execute(s -> em.find(Booking.class, existing.getId())).getVoucherDiscount()).isEqualByComparingTo("100");
        assertThat(tx.execute(s -> service.consumeForBooking(existing.getId(), selection)).getDiscountAmount()).isEqualByComparingTo("100");
    }
    @Test void recipientSearchUsesIdentifiersAndOnlyReturnsActivePlayers() throws Exception {
        for (String query : List.of(player.getUsername().substring(1), player.getEmail().toUpperCase(), player.getPhone())) {
            mvc.perform(get("/api/owner/vouchers/recipients").header("Authorization",token(owner))
                    .header("X-Location-Id",location.getId()).param("q",query))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.data.content[0].id").value(player.getId()))
                    .andExpect(jsonPath("$.data.content[0].passwordHash").doesNotExist());
        }
        mvc.perform(get("/api/owner/vouchers/recipients").header("Authorization",token(owner))
                .header("X-Location-Id",location.getId()).param("q",owner.getEmail()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(0));
        player.setStatus(AccountStatus.LOCKED); accounts.saveAndFlush(player);
        mvc.perform(get("/api/owner/vouchers/recipients").header("Authorization",token(owner))
                .header("X-Location-Id",location.getId()).param("q",player.getEmail()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(0));
    }

    @Test void recipientApisRequireOwnerScopeAndValidatePaging() throws Exception {
        Voucher v=voucher(VoucherTargetGroup.SPECIFIED);
        for (String path : List.of("/api/owner/vouchers/recipients?q=test", "/api/owner/vouchers/"+v.getId()+"/grants")) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
            mvc.perform(get(path).header("Authorization",token(player))).andExpect(status().isForbidden());
            mvc.perform(get(path).header("Authorization",token(other))).andExpect(status().isForbidden());
        }
        mvc.perform(get("/api/owner/vouchers/recipients").header("Authorization",token(owner))
                .header("X-Location-Id",location.getId()).param("q","a")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/owner/vouchers/"+v.getId()+"/grants").header("Authorization",token(owner))
                .header("X-Location-Id",location.getId()).param("size","101")).andExpect(status().isBadRequest());
        Location second=locations.saveAndFlush(Location.builder().ownerId(owner.getId()).name("Other grants").address("Other")
                .contactPhone("0987654321").latitude(BigDecimal.ONE).longitude(BigDecimal.ONE).build());
        try {
            mvc.perform(get("/api/owner/vouchers/"+v.getId()+"/grants").header("Authorization",token(owner))
                    .header("X-Location-Id",second.getId())).andExpect(status().isForbidden());
        } finally { locations.deleteById(second.getId()); }
    }

    @Test void personalGrantIsPrivateAndCannotBeStolen() throws Exception {
        Voucher v=voucher(VoucherTargetGroup.SPECIFIED);
        var r=mvc.perform(post("/api/owner/vouchers/"+v.getId()+"/grants").header("Authorization",token(owner)).header("X-Location-Id",location.getId())
                .contentType(MediaType.APPLICATION_JSON).content("{\"playerIds\":["+player.getId()+"]}"))
                .andExpect(status().isCreated()).andReturn();
        long grant=json.readTree(r.getResponse().getContentAsString()).at("/data/0/grantId").asLong();
        mvc.perform(get("/api/owner/vouchers/"+v.getId()+"/grants").header("Authorization",token(owner)).header("X-Location-Id",location.getId()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.content[0].username").value(player.getUsername()))
                .andExpect(jsonPath("$.data.content[0].grantId").value(grant));
        mvc.perform(get("/api/me/vouchers").header("Authorization",token(player))).andExpect(jsonPath("$.data.totalElements").value(1));
        mvc.perform(get("/api/me/vouchers").header("Authorization",token(other))).andExpect(jsonPath("$.data.totalElements").value(0));
        VoucherCheckRequest request=new VoucherCheckRequest(location.getId(),BigDecimal.valueOf(1000),new VoucherSelection(null,grant));
        mvc.perform(post("/api/vouchers/check").header("Authorization",token(other)).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(request))).andExpect(status().isBadRequest());
        mvc.perform(post("/api/vouchers/check").header("Authorization",token(player)).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(request)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.discountAmount").value(100));
        assertThat(vouchers.findById(v.getId()).orElseThrow().getUsedCount()).isZero();
    }
    @Test void stoppedVoucherKeepsExistingPersonalGrantUntilExpiry() throws Exception {
        Voucher v = voucher(VoucherTargetGroup.SPECIFIED);
        VoucherGrant g = grants.saveAndFlush(VoucherGrant.builder().voucherId(v.getId()).playerId(player.getId())
                .expiresAt(LocalDateTime.now().plusDays(1)).build());
        var selection = new VoucherSelection(null, g.getId());
        var request = new VoucherCheckRequest(location.getId(), BigDecimal.valueOf(1000), selection);

        mvc.perform(post("/api/owner/vouchers/"+v.getId()+"/stop").header("Authorization",token(owner)).header("X-Location-Id",location.getId()))
                .andExpect(status().isOk());
        mvc.perform(post("/api/owner/vouchers/"+v.getId()+"/grants").header("Authorization",token(owner)).header("X-Location-Id",location.getId())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"playerIds\":["+player.getId()+"]}"))
                .andExpect(status().isConflict());
        boolean batchGranted = tx.execute(s -> service.grantForBatchOffer(v.getId(), player.getId(), "Batch test"));
        assertThat(batchGranted).isFalse();
        assertThatThrownBy(() -> service.check(UserPrincipal.create(other), request))
                .isInstanceOf(AppException.class).hasMessageContaining("cá nhân không khả dụng");
        assertThat(service.check(UserPrincipal.create(player), request).discountAmount()).isEqualByComparingTo("100");

        Booking booking = booking(player);
        tx.executeWithoutResult(s -> {
            service.consumeForBooking(booking.getId(), selection);
            em.find(Booking.class, booking.getId()).setStatus(BookingStatus.CANCELLED_BY_FACILITY);
            service.restoreForFailedBooking(booking.getId());
        });
        assertThat(service.check(UserPrincipal.create(player), request).discountAmount()).isEqualByComparingTo("100");
        g = grants.findById(g.getId()).orElseThrow();
        g.setExpiresAt(LocalDateTime.now().minusMinutes(1));
        grants.saveAndFlush(g);
        assertThatThrownBy(() -> service.check(UserPrincipal.create(player), request))
                .isInstanceOf(AppException.class).hasMessageContaining("cá nhân không khả dụng");
    }
    @Test void consumeRollbackIdempotencyAndRestoreGrant() {
        Voucher v=voucher(VoucherTargetGroup.SPECIFIED); Booking b=booking(player);
        VoucherGrant g=grants.saveAndFlush(VoucherGrant.builder().voucherId(v.getId()).playerId(player.getId()).expiresAt(LocalDateTime.now().plusDays(1)).build());
        VoucherSelection selection=new VoucherSelection(null,g.getId());
        assertThatThrownBy(() -> tx.execute(s -> { service.consumeForBooking(b.getId(),selection); throw new AppException("Simulated booking failure"); })).isInstanceOf(AppException.class);
        assertThat(vouchers.findById(v.getId()).orElseThrow().getUsedCount()).isZero(); assertThat(usages.findByBookingId(b.getId())).isEmpty();
        tx.executeWithoutResult(s -> { long first=service.consumeForBooking(b.getId(),selection).getId(); assertThat(service.consumeForBooking(b.getId(),selection).getId()).isEqualTo(first); });
        assertThat(vouchers.findById(v.getId()).orElseThrow().getUsedCount()).isEqualTo(1);
        assertThat(grants.findById(g.getId()).orElseThrow().getStatus()).isEqualTo(VoucherGrantStatus.USED);
        tx.executeWithoutResult(s -> { em.find(Booking.class,b.getId()).setStatus(BookingStatus.EXPIRED); service.restoreForFailedBooking(b.getId()); service.restoreForFailedBooking(b.getId()); });
        assertThat(vouchers.findById(v.getId()).orElseThrow().getBudgetUsed()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(grants.findById(g.getId()).orElseThrow().getStatus()).isEqualTo(VoucherGrantStatus.AVAILABLE);
        assertThat(usages.findByBookingId(b.getId()).orElseThrow().getStatus()).isEqualTo(VoucherUsageStatus.RETURNED);
    }
    @Test void concurrencyCannotOverspendLastUse() throws Exception {
        Voucher v=voucher(VoucherTargetGroup.ALL_PLAYERS); Booking a=booking(player),b=booking(other);
        var pool=Executors.newFixedThreadPool(2); var start=new CountDownLatch(1);
        java.util.function.Function<Long,Callable<Boolean>> consume=id -> () -> { start.await(); try { tx.execute(s -> service.consumeForBooking(id,new VoucherSelection(v.getCode(),null))); return true; } catch(AppException ex) { return false; } };
        try { var first=pool.submit(consume.apply(a.getId())); var second=pool.submit(consume.apply(b.getId())); start.countDown();
            assertThat(List.of(first.get(25,TimeUnit.SECONDS),second.get(25,TimeUnit.SECONDS))).containsExactlyInAnyOrder(true,false);
            assertThat(vouchers.findById(v.getId()).orElseThrow().getUsedCount()).isEqualTo(1);
            assertThat(vouchers.findById(v.getId()).orElseThrow().getBudgetUsed()).isEqualByComparingTo("100");
        } finally { pool.shutdownNow(); pool.awaitTermination(10,TimeUnit.SECONDS); }
    }
    @Test void eventDateAndMinimumBoundariesDoNotConsumeBudgetInPreview() {
        Voucher v=voucher(VoucherTargetGroup.ALL_PLAYERS);
        v.setValidFrom(LocalDate.now().plusDays(1)); v=vouchers.saveAndFlush(v);
        var check=new VoucherCheckRequest(location.getId(),BigDecimal.valueOf(500),new VoucherSelection(v.getCode(),null));
        assertThatThrownBy(() -> service.check(UserPrincipal.create(player),check)).hasMessageContaining("thời hạn");
        v.setValidFrom(LocalDate.now()); v.setValidTo(LocalDate.now()); v=vouchers.saveAndFlush(v);
        assertThatThrownBy(() -> service.check(UserPrincipal.create(player),new VoucherCheckRequest(location.getId(),BigDecimal.valueOf(499),check.selection())))
                .hasMessageContaining("tối thiểu");
        for(int i=0;i<2;i++) assertThat(service.check(UserPrincipal.create(player),check).discountAmount()).isEqualByComparingTo("100");
        Voucher stored=vouchers.findById(v.getId()).orElseThrow();
        assertThat(stored.getUsedCount()).isZero(); assertThat(stored.getBudgetUsed()).isZero();
        v.setValidFrom(LocalDate.now().minusDays(2)); v.setValidTo(LocalDate.now().minusDays(1)); vouchers.saveAndFlush(v);
        assertThatThrownBy(() -> service.check(UserPrincipal.create(player),check)).hasMessageContaining("thời hạn");
    }
    @Test void concurrentEventRedemptionsCannotOverspendBudgetEvenWithUsesRemaining() throws Exception {
        Voucher v=voucher(VoucherTargetGroup.ALL_PLAYERS); v.setMaxTotalUses(5); v=vouchers.saveAndFlush(v);
        Long id=v.getId(); String code=v.getCode(); Booking a=booking(player),b=booking(other);
        var pool=Executors.newFixedThreadPool(2); var start=new CountDownLatch(1);
        java.util.function.Function<Long,Callable<Boolean>> consume=bookingId -> () -> { start.await();
            try { tx.execute(s -> service.consumeForBooking(bookingId,new VoucherSelection(code,null))); return true; }
            catch(AppException ex) { assertThat(ex.getMessage()).contains("ngân sách"); return false; } };
        try { var first=pool.submit(consume.apply(a.getId())); var second=pool.submit(consume.apply(b.getId())); start.countDown();
            assertThat(List.of(first.get(25,TimeUnit.SECONDS),second.get(25,TimeUnit.SECONDS))).containsExactlyInAnyOrder(true,false);
            assertThat(vouchers.findById(id).orElseThrow().getUsedCount()).isEqualTo(1);
            assertThat(vouchers.findById(id).orElseThrow().getBudgetUsed()).isEqualByComparingTo("100");
        } finally { pool.shutdownNow(); pool.awaitTermination(10,TimeUnit.SECONDS); }
    }
    @Test void renewalCannotEraseSpentBudgetOrUsesAndWorksBeforeExpiryJob() throws Exception {
        Voucher v=voucher(VoucherTargetGroup.ALL_PLAYERS); v.setMaxTotalUses(3); v.setBudget(BigDecimal.valueOf(300)); v=vouchers.saveAndFlush(v);
        Booking a=booking(player),b=booking(other); var selection=new VoucherSelection(v.getCode(),null);
        tx.executeWithoutResult(s -> {service.consumeForBooking(a.getId(),selection);service.consumeForBooking(b.getId(),selection);});
        v=vouchers.findById(v.getId()).orElseThrow(); v.setValidFrom(LocalDate.now().minusDays(2)); v.setValidTo(LocalDate.now().minusDays(1)); v=vouchers.saveAndFlush(v);
        int version=v.getVersion(); String path="/api/owner/vouchers/"+v.getId();
        var body=(com.fasterxml.jackson.databind.node.ObjectNode)json.valueToTree(write(v.getCode(),VoucherTargetGroup.ALL_PLAYERS));
        body.put("maxTotalUses",1); body.put("budget",300);
        mvc.perform(patch(path).header("Authorization",token(owner)).header("X-Location-Id",location.getId()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("version",version,"voucher",body)))).andExpect(status().isBadRequest());
        body.put("maxTotalUses",3); body.put("budget",199);
        mvc.perform(patch(path).header("Authorization",token(owner)).header("X-Location-Id",location.getId()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("version",version,"voucher",body)))).andExpect(status().isBadRequest());
        assertThat(vouchers.findById(v.getId()).orElseThrow().getVersion()).isEqualTo(version);
        body.put("budget",300);
        mvc.perform(patch(path).header("Authorization",token(owner)).header("X-Location-Id",location.getId()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("version",version,"voucher",body))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.data.usedCount").value(2)).andExpect(jsonPath("$.data.budgetUsed").value(200));
        assertThatThrownBy(() -> service.check(UserPrincipal.create(player),new VoucherCheckRequest(location.getId(),BigDecimal.valueOf(1000),selection)))
                .hasMessageContaining("cá nhân");
    }
    @Test void legacyEventLimitsRequireOwnerVersionAndPreserveExistingConfiguration() throws Exception {
        Voucher v=voucher(VoucherTargetGroup.ALL_PLAYERS); v.setMaxTotalUses(null); v.setBudget(null); v.setUsedCount(2); v.setBudgetUsed(BigDecimal.valueOf(200)); v=vouchers.saveAndFlush(v);
        String path="/api/owner/vouchers/"+v.getId()+"/campaign-limits"; int version=v.getVersion();
        var check=new VoucherCheckRequest(location.getId(),BigDecimal.valueOf(1000),new VoucherSelection(v.getCode(),null));
        assertThatThrownBy(() -> service.check(UserPrincipal.create(player),check)).hasMessageContaining("thiếu hạn mức");
        var body=new VoucherCampaignLimitsRequest(version,1,3,BigDecimal.valueOf(300));
        mvc.perform(patch(path).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body))).andExpect(status().isUnauthorized());
        mvc.perform(patch(path).header("Authorization",token(player)).header("X-Location-Id",location.getId()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body))).andExpect(status().isForbidden());
        Location second=locations.saveAndFlush(Location.builder().ownerId(owner.getId()).name("Other").address("Other")
                .contactPhone("0987654321").latitude(BigDecimal.ONE).longitude(BigDecimal.ONE).build());
        try { mvc.perform(patch(path).header("Authorization",token(owner)).header("X-Location-Id",second.getId()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body))).andExpect(status().isForbidden()); }
        finally { locations.deleteById(second.getId()); }
        for(var invalid:List.of(new VoucherCampaignLimitsRequest(version+1,1,3,BigDecimal.valueOf(300)),
                new VoucherCampaignLimitsRequest(version,2,3,BigDecimal.valueOf(300))))
            mvc.perform(patch(path).header("Authorization",token(owner)).header("X-Location-Id",location.getId()).contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsString(invalid))).andExpect(status().isConflict());
        for(var invalid:List.of(new VoucherCampaignLimitsRequest(version,1,1,BigDecimal.valueOf(300)),
                new VoucherCampaignLimitsRequest(version,1,3,BigDecimal.valueOf(199)),new VoucherCampaignLimitsRequest(version,0,3,BigDecimal.valueOf(300))))
            mvc.perform(patch(path).header("Authorization",token(owner)).header("X-Location-Id",location.getId()).contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsString(invalid))).andExpect(status().isBadRequest());
        mvc.perform(patch(path).header("Authorization",token(owner)).header("X-Location-Id",location.getId()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body))).andExpect(status().isOk()).andExpect(jsonPath("$.data.usedCount").value(2)).andExpect(jsonPath("$.data.budgetUsed").value(200));
        Voucher stored=vouchers.findById(v.getId()).orElseThrow();
        assertThat(stored.getCode()).isEqualTo(v.getCode()); assertThat(stored.getValidTo()).isEqualTo(v.getValidTo());
        assertThat(stored.getDiscountValue()).isEqualByComparingTo(v.getDiscountValue());
        assertThat(service.check(UserPrincipal.create(player),check).discountAmount()).isEqualByComparingTo("100");
        mvc.perform(patch(path).header("Authorization",token(owner)).header("X-Location-Id",location.getId()).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body))).andExpect(status().isConflict());
    }
    @Test void eventCampaignRequiresBothDatesAndExplicitLimits() throws Exception {
        for(String field:List.of("validFrom","validTo","maxTotalUses","budget")) {
            var body=(com.fasterxml.jackson.databind.node.ObjectNode)json.valueToTree(write("REQ"+suffix,VoucherTargetGroup.ALL_PLAYERS)); body.putNull(field);
            mvc.perform(post("/api/owner/vouchers").header("Authorization",token(owner)).header("X-Location-Id",location.getId())
                    .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body))).andExpect(status().isBadRequest());
        }
        assertThat(vouchers.findByLocationIdAndSourceOrderByMinOrderAmountAscIdAsc(location.getId(),VoucherSource.CAMPAIGN)).isEmpty();
    }
    @Test void newPlayerAndMinimumAmountRules() {
        Voucher v=voucher(VoucherTargetGroup.NEW_PLAYERS);
        assertThatThrownBy(() -> service.check(UserPrincipal.create(player),new VoucherCheckRequest(location.getId(),BigDecimal.valueOf(100),new VoucherSelection(v.getCode(),null))))
                .isInstanceOf(AppException.class).hasMessageContaining("tối thiểu");
        Booking b=booking(player);
        assertThat(service.check(UserPrincipal.create(player),new VoucherCheckRequest(location.getId(),BigDecimal.valueOf(1000),new VoucherSelection(v.getCode(),null))).discountAmount()).isEqualByComparingTo("100");
        tx.executeWithoutResult(s -> {
            em.find(Booking.class,b.getId()).setStatus(BookingStatus.CANCELLED_BY_FACILITY);
            em.persist(com.sep490.bms.entity.payment.Payment.builder().locationId(location.getId()).bookingId(b.getId()).amountDue(b.getFinalAmount())
                    .status(PaymentStatus.CONFIRMED).confirmedBy(owner.getId()).confirmedAt(LocalDateTime.now()).build());
        });
        assertThatThrownBy(() -> service.check(UserPrincipal.create(player),new VoucherCheckRequest(location.getId(),BigDecimal.valueOf(1000),new VoucherSelection(v.getCode(),null))))
                .isInstanceOf(AppException.class).hasMessageContaining("Player mới");
    }
    @Test void percentageExpiryBudgetAndPerPlayerLimits() {
        Voucher v=voucher(VoucherTargetGroup.ALL_PLAYERS);
        v.setDiscountType(DiscountType.PERCENT); v.setDiscountValue(BigDecimal.valueOf(33)); v.setMaxDiscountAmount(BigDecimal.valueOf(1000)); v.setBudget(BigDecimal.valueOf(1000)); v.setMaxTotalUses(5);
        v=vouchers.saveAndFlush(v);
        var request=new VoucherCheckRequest(location.getId(),BigDecimal.valueOf(1001),new VoucherSelection(v.getCode(),null));
        assertThat(service.check(UserPrincipal.create(player),request).discountAmount()).isEqualByComparingTo("330");
        v.setBudget(BigDecimal.valueOf(100)); v=vouchers.saveAndFlush(v);
        assertThatThrownBy(() -> service.check(UserPrincipal.create(player),request)).hasMessageContaining("ngân sách");
        v.setBudget(BigDecimal.valueOf(1000)); v.setValidTo(LocalDate.now().minusDays(1)); v=vouchers.saveAndFlush(v);
        assertThatThrownBy(() -> service.check(UserPrincipal.create(player),request)).hasMessageContaining("thời hạn");
        v.setValidTo(LocalDate.now().plusDays(1)); v=vouchers.saveAndFlush(v);
        Booking b=booking(player);
        tx.executeWithoutResult(s -> service.consumeForBooking(b.getId(),request.selection()));
        assertThatThrownBy(() -> service.check(UserPrincipal.create(player),request)).hasMessageContaining("cá nhân");
    }
    @Test void percentCampaignRequiresValidCapAndReturnsIt() throws Exception {
        var body=json.valueToTree(write("CAP"+suffix,VoucherTargetGroup.ALL_PLAYERS));
        var object=(com.fasterxml.jackson.databind.node.ObjectNode)body;
        object.put("discountType","PERCENT"); object.put("discountValue",10); object.put("budget",1000000);
        String[] invalid={"null","0","-1","0.5","1000000000000"};
        for(String cap:invalid) {
            object.set("maxDiscountAmount",json.readTree(cap));
            mvc.perform(post("/api/owner/vouchers").header("Authorization",token(owner)).header("X-Location-Id",location.getId())
                    .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(object))).andExpect(status().isBadRequest());
        }
        object.put("maxDiscountAmount",200000);
        mvc.perform(post("/api/owner/vouchers").header("Authorization",token(owner)).header("X-Location-Id",location.getId())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(object)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.maxDiscountAmount").value(200000));
    }
    @Test void legacyCapCanOnlyBeAddedOnceByItsOwnerWithCurrentVersion() throws Exception {
        Voucher v=voucher(VoucherTargetGroup.ALL_PLAYERS); v.setDiscountType(DiscountType.PERCENT); v.setDiscountValue(BigDecimal.TEN);
        v=vouchers.saveAndFlush(v);
        Long id=v.getId(); int version=v.getVersion();
        var request=new VoucherCheckRequest(location.getId(),BigDecimal.valueOf(50000000),new VoucherSelection(v.getCode(),null));
        assertThatThrownBy(() -> service.check(UserPrincipal.create(player),request)).hasMessageContaining("mức giảm tối đa");
        var cap=new VoucherMaxDiscountRequest(version,BigDecimal.valueOf(50));
        String path="/api/owner/vouchers/"+id+"/max-discount";
        mvc.perform(patch(path).header("Authorization",token(player)).header("X-Location-Id",location.getId())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(cap))).andExpect(status().isForbidden());
        mvc.perform(patch(path).header("Authorization",token(owner)).header("X-Location-Id",location.getId())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(new VoucherMaxDiscountRequest(version+1,BigDecimal.valueOf(50)))))
                .andExpect(status().isConflict());
        mvc.perform(patch(path).header("Authorization",token(owner)).header("X-Location-Id",location.getId())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(cap)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.maxDiscountAmount").value(50));
        assertThat(service.check(UserPrincipal.create(player),request).discountAmount()).isEqualByComparingTo("50");
        mvc.perform(patch(path).header("Authorization",token(owner)).header("X-Location-Id",location.getId())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(cap))).andExpect(status().isConflict());
        assertThat(vouchers.findById(id).orElseThrow().getBudget()).isEqualByComparingTo("100");
    }
    @Test void bookingConsumesAndRestoresOnlyCappedAmountOnce() {
        Voucher v=voucher(VoucherTargetGroup.ALL_PLAYERS); v.setDiscountType(DiscountType.PERCENT); v.setDiscountValue(BigDecimal.TEN);
        v.setMaxDiscountAmount(BigDecimal.valueOf(200000)); v.setBudget(BigDecimal.valueOf(200000)); v=vouchers.saveAndFlush(v);
        Long voucherId=v.getId(); var selection=new VoucherSelection(v.getCode(),null);
        Booking b=booking(player);
        tx.executeWithoutResult(s -> {var stored=em.find(Booking.class,b.getId()); stored.setListAmount(BigDecimal.valueOf(50000000)); stored.setFinalAmount(BigDecimal.valueOf(50000000));});
        tx.executeWithoutResult(s -> {service.consumeForBooking(b.getId(),selection); service.consumeForBooking(b.getId(),selection);});
        assertThat(usages.findByBookingId(b.getId()).orElseThrow().getDiscountAmount()).isEqualByComparingTo("200000");
        assertThat(vouchers.findById(voucherId).orElseThrow().getBudgetUsed()).isEqualByComparingTo("200000");
        tx.executeWithoutResult(s -> {var stored=em.find(Booking.class,b.getId()); assertThat(stored.getFinalAmount()).isEqualByComparingTo("49800000"); stored.setStatus(BookingStatus.EXPIRED);});
        tx.executeWithoutResult(s -> {service.restoreForFailedBooking(b.getId()); service.restoreForFailedBooking(b.getId());});
        var restored=vouchers.findById(voucherId).orElseThrow();
        assertThat(restored.getUsedCount()).isZero(); assertThat(restored.getBudgetUsed()).isZero();
    }
    @Test void welcomeConfigurationHasNoCampaignExpiryOrBudgetAndPublishes() throws Exception {
        var body=(com.fasterxml.jackson.databind.node.ObjectNode)json.valueToTree(write("NEW"+suffix,VoucherTargetGroup.ALL_PLAYERS));
        body.put("targetGroup","NEW_PLAYERS"); body.putNull("validFrom"); body.putNull("validTo");
        body.putNull("grantValidDays"); body.putNull("maxTotalUses"); body.putNull("budget"); body.put("maxUsesPerPlayer",1);
        String response=mvc.perform(post("/api/owner/vouchers").header("Authorization",token(owner)).header("X-Location-Id",location.getId())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body))).andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.maxUsesPerPlayer").value(1)).andReturn().getResponse().getContentAsString();
        var created=json.readTree(response).path("data");
        assertThat(created.path("validTo").isNull()).isTrue(); assertThat(created.path("budget").isNull()).isTrue();
        long id=created.path("id").asLong();
        mvc.perform(post("/api/owner/vouchers/"+id+"/publish").header("Authorization",token(owner)).header("X-Location-Id",location.getId()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("PUBLISHED"));
        assertThat(service.check(UserPrincipal.create(player),new VoucherCheckRequest(location.getId(),BigDecimal.valueOf(1000),new VoucherSelection("NEW"+suffix,null))).discountAmount()).isEqualByComparingTo("100");
        body.put("code","BAD"+suffix); body.put("maxUsesPerPlayer",2);
        mvc.perform(post("/api/owner/vouchers").header("Authorization",token(owner)).header("X-Location-Id",location.getId())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body))).andExpect(status().isBadRequest());
    }
    private com.fasterxml.jackson.databind.node.ObjectNode welcomeWrite(String code) {
        var body=(com.fasterxml.jackson.databind.node.ObjectNode)json.valueToTree(write(code,VoucherTargetGroup.ALL_PLAYERS));
        body.put("targetGroup","NEW_PLAYERS"); body.putNull("validFrom"); body.putNull("validTo");
        body.putNull("grantValidDays"); body.putNull("maxTotalUses"); body.putNull("budget"); body.put("maxUsesPerPlayer",1);
        return body;
    }
    @Test void oneWelcomeVoucherCanBeEditedWithoutResettingUsageOrBookingPrice() throws Exception {
        var v=voucher(VoucherTargetGroup.NEW_PLAYERS);
        var booked=booking(player);
        tx.executeWithoutResult(s -> service.consumeForBooking(booked.getId(),new VoucherSelection(v.getCode(),null)));
        var before=vouchers.findById(v.getId()).orElseThrow();
        var changed=welcomeWrite("EDIT"+suffix); changed.put("discountValue",200);
        var update=json.createObjectNode().put("version",before.getVersion()); update.set("voucher",changed);
        mvc.perform(patch("/api/owner/vouchers/"+v.getId()).header("Authorization",token(owner)).header("X-Location-Id",location.getId())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(update)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.id").value(v.getId()))
                .andExpect(jsonPath("$.data.status").value("PUBLISHED")).andExpect(jsonPath("$.data.usedCount").value(1));
        var stored=vouchers.findById(v.getId()).orElseThrow();
        assertThat(stored.getBudgetUsed()).isEqualByComparingTo(before.getBudgetUsed());
        assertThat(usages.findByBookingId(booked.getId()).orElseThrow().getVoucherId()).isEqualTo(v.getId());
        assertThat(usages.findByBookingId(booked.getId()).orElseThrow().getDiscountAmount()).isEqualByComparingTo("100");
        assertThatThrownBy(() -> service.check(UserPrincipal.create(player),new VoucherCheckRequest(location.getId(),BigDecimal.valueOf(1000),new VoucherSelection(stored.getCode(),null))))
                .hasMessageContaining("ưu đãi người mới");
        mvc.perform(patch("/api/owner/vouchers/"+v.getId()).header("Authorization",token(owner)).header("X-Location-Id",location.getId())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(update))).andExpect(status().isConflict());
        mvc.perform(post("/api/owner/vouchers/"+v.getId()+"/stop").header("Authorization",token(owner)).header("X-Location-Id",location.getId())).andExpect(status().isOk());
        mvc.perform(post("/api/owner/vouchers").header("Authorization",token(owner)).header("X-Location-Id",location.getId())
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(welcomeWrite("SECOND"+suffix)))).andExpect(status().isConflict());
        mvc.perform(post("/api/owner/vouchers/"+v.getId()+"/publish").header("Authorization",token(owner)).header("X-Location-Id",location.getId()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.id").value(v.getId()));
    }
    @Test void concurrentWelcomeCreationOnlyCreatesOneRow() throws Exception {
        var ready=new CountDownLatch(2); var start=new CountDownLatch(1); var pool=Executors.newFixedThreadPool(2);
        String authorization=token(owner);
        try {
            var jobs=new ArrayList<Future<Integer>>();
            for (int i=0;i<2;i++) {
                final String payload=json.writeValueAsString(welcomeWrite("ONLY"+i+suffix));
                jobs.add(pool.submit(() -> { ready.countDown(); start.await(5,TimeUnit.SECONDS);
                    return mvc.perform(post("/api/owner/vouchers").header("Authorization",authorization).header("X-Location-Id",location.getId())
                            .contentType(MediaType.APPLICATION_JSON).content(payload)).andReturn().getResponse().getStatus(); }));
            }
            assertThat(ready.await(5,TimeUnit.SECONDS)).isTrue(); start.countDown();
            assertThat(List.of(jobs.get(0).get(10,TimeUnit.SECONDS),jobs.get(1).get(10,TimeUnit.SECONDS))).containsExactlyInAnyOrder(201,409);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM voucher WHERE location_id=? AND source='CAMPAIGN' AND target_group='NEW_PLAYERS'",Integer.class,location.getId())).isEqualTo(1);
        } finally { start.countDown(); pool.shutdownNow(); }
    }
    @Test void cannotReclassifyEventAndWelcomeVouchersAndRewriteEligibilityHistory() throws Exception {
        var welcome=voucher(VoucherTargetGroup.NEW_PLAYERS); welcome.setCode("WELCOME"+suffix); welcome=vouchers.saveAndFlush(welcome);
        var event=voucher(VoucherTargetGroup.ALL_PLAYERS); event.setStatus(VoucherStatus.DRAFT); event=vouchers.saveAndFlush(event);
        var originals=List.of(event,welcome);
        List<JsonNode> changes=List.of(welcomeWrite("BECOME"+suffix),json.valueToTree(write("EVENT"+suffix,VoucherTargetGroup.ALL_PLAYERS)));
        for (int i=0;i<originals.size();i++) {
            var body=json.createObjectNode().put("version",originals.get(i).getVersion()); body.set("voucher",changes.get(i));
            mvc.perform(patch("/api/owner/vouchers/"+originals.get(i).getId()).header("Authorization",token(owner)).header("X-Location-Id",location.getId())
                    .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body))).andExpect(status().isConflict());
        }
    }
    @Test void databaseAlsoRejectsASecondWelcomeVoucher() {
        voucher(VoucherTargetGroup.NEW_PLAYERS);
        assertThatThrownBy(() -> vouchers.saveAndFlush(Voucher.builder().locationId(location.getId()).code("OTHER"+suffix).name("Trùng người mới")
                .source(VoucherSource.CAMPAIGN).targetGroup(VoucherTargetGroup.NEW_PLAYERS).discountType(DiscountType.AMOUNT)
                .discountValue(BigDecimal.valueOf(100)).build()))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class)
                .rootCause().hasMessageContaining("ux_voucher_new_player_location");
    }
    @Test void editedWelcomeVoucherKeepsOneClaimAndFailedBookingReturnsIt() {
        Voucher first=voucher(VoucherTargetGroup.NEW_PLAYERS); first.setCode("FIRST"+suffix); first=vouchers.saveAndFlush(first);
        Booking a=booking(player),b=booking(player);
        var one=new VoucherSelection(first.getCode(),null);
        tx.executeWithoutResult(s -> { service.consumeForBooking(a.getId(),one); service.consumeForBooking(a.getId(),one); });
        Long voucherId=first.getId();
        tx.executeWithoutResult(s -> em.find(Voucher.class,voucherId).setCode("EDITED"+suffix));
        var two=new VoucherSelection("EDITED"+suffix,null);
        assertThatThrownBy(() -> service.check(UserPrincipal.create(player),new VoucherCheckRequest(location.getId(),BigDecimal.valueOf(1000),two)))
                .hasMessageContaining("ưu đãi người mới");
        assertThatThrownBy(() -> tx.executeWithoutResult(s -> service.consumeForBooking(b.getId(),two))).hasMessageContaining("ưu đãi người mới");
        tx.executeWithoutResult(s -> {em.find(Booking.class,a.getId()).setStatus(BookingStatus.PAYMENT_REJECTED); service.restoreForFailedBooking(a.getId());});
        assertThat(usages.countNewPlayerUsesAtLocation(player.getId(),location.getId())).isZero();
        tx.executeWithoutResult(s -> service.consumeForBooking(b.getId(),two));
        assertThat(usages.countNewPlayerUsesAtLocation(player.getId(),location.getId())).isEqualTo(1);
    }
    @Test void concurrentWelcomeBookingsCanOnlyClaimOnce() throws Exception {
        Voucher first=voucher(VoucherTargetGroup.NEW_PLAYERS); first.setCode("FIRST"+suffix); first=vouchers.saveAndFlush(first);
        Voucher second=first;
        Booking a=booking(player),b=booking(player);
        var selections=List.of(new VoucherSelection(first.getCode(),null),new VoucherSelection(second.getCode(),null));
        var bookings=List.of(a,b); var ready=new CountDownLatch(2); var start=new CountDownLatch(1);
        var pool=Executors.newFixedThreadPool(2);
        try {
            List<Future<Boolean>> jobs=new ArrayList<>();
            for(int i=0;i<2;i++) {final int index=i; jobs.add(pool.submit(() -> {
                ready.countDown(); start.await(5,TimeUnit.SECONDS);
                try {
                    tx.executeWithoutResult(s -> {
                        // Same ordering as F3: venue, player, booking, voucher.
                        em.find(Location.class,location.getId(),jakarta.persistence.LockModeType.PESSIMISTIC_WRITE);
                        accounts.findByIdForUpdate(player.getId()).orElseThrow();
                        service.consumeForBooking(bookings.get(index).getId(),selections.get(index));
                    }); return true;
                } catch(AppException rejected) {return false;}
            })); }
            assertThat(ready.await(5,TimeUnit.SECONDS)).isTrue(); start.countDown();
            int succeeded=0; for(var job:jobs) if(job.get(10,TimeUnit.SECONDS)) succeeded++;
            assertThat(succeeded).isEqualTo(1);
            assertThat(usages.countNewPlayerUsesAtLocation(player.getId(),location.getId())).isEqualTo(1);
        } finally {start.countDown(); pool.shutdownNow();}
    }
    @Test void welcomeEligibilityIsPerVenueAndConfirmedPaymentAlwaysEndsIt() {
        var v=voucher(VoucherTargetGroup.NEW_PLAYERS);
        Booking a=booking(player); var selection=new VoucherSelection(v.getCode(),null);
        tx.executeWithoutResult(s -> service.consumeForBooking(a.getId(),selection));
        Location second=locations.saveAndFlush(Location.builder().ownerId(owner.getId()).name("Địa điểm mới").address("Test")
                .contactPhone("0987654321").latitude(BigDecimal.ONE).longitude(BigDecimal.ONE).build());
        Voucher other=vouchers.saveAndFlush(Voucher.builder().locationId(second.getId()).code("NEW").name("Chào người mới")
                .source(VoucherSource.CAMPAIGN).targetGroup(VoucherTargetGroup.NEW_PLAYERS).discountType(DiscountType.AMOUNT)
                .discountValue(BigDecimal.valueOf(100)).status(VoucherStatus.PUBLISHED).maxUsesPerPlayer(1).build());
        try {
            assertThat(service.check(UserPrincipal.create(player),new VoucherCheckRequest(second.getId(),BigDecimal.valueOf(1000),new VoucherSelection("NEW",null))).discountAmount()).isEqualByComparingTo("100");
            tx.executeWithoutResult(s -> {
                em.find(Booking.class,a.getId()).setStatus(BookingStatus.CANCELLED_BY_FACILITY);
                em.persist(com.sep490.bms.entity.payment.Payment.builder().locationId(location.getId()).bookingId(a.getId()).amountDue(a.getFinalAmount())
                        .status(PaymentStatus.CONFIRMED).confirmedBy(owner.getId()).confirmedAt(LocalDateTime.now()).build());
                service.restoreForFailedBooking(a.getId());
            });
            assertThatThrownBy(() -> service.check(UserPrincipal.create(player),new VoucherCheckRequest(location.getId(),BigDecimal.valueOf(1000),selection)))
                    .hasMessageContaining("Player mới");
        } finally {vouchers.deleteById(other.getId()); locations.deleteById(second.getId());}
    }
    @Test void openApiContractAndInputValidation() throws Exception {
        String body=mvc.perform(get("/v3/api-docs/f6-vouchers")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode api=json.readTree(body);
        assertThat(api.at("/paths/~1api~1owner~1vouchers/post/responses/201").isMissingNode()).isFalse();
        assertThat(api.at("/paths/~1api~1locations~1{id}~1vouchers/get/security").size()).isZero();
        assertThat(api.at("/paths/~1api~1owner~1vouchers/post/parameters").toString()).contains("X-Location-Id");
        java.nio.file.Files.writeString(java.nio.file.Path.of("target/f6-openapi.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(api));
        mvc.perform(post("/api/owner/vouchers").header("Authorization",token(owner)).header("X-Location-Id",location.getId()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"bad\",\"discountValue\":-1}")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/locations/"+location.getId()+"/vouchers?size=101")).andExpect(status().isBadRequest());
    }
}
