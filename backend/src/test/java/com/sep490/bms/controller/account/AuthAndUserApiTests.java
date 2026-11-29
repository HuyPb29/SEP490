package com.sep490.bms.controller.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sep490.bms.dto.request.CreateStaffRequest;
import com.sep490.bms.dto.request.ForgotPasswordRequest;
import com.sep490.bms.dto.request.LoginRequest;
import com.sep490.bms.dto.request.RegisterRequest;
import com.sep490.bms.dto.request.ResendOtpRequest;
import com.sep490.bms.dto.request.ResetPasswordRequest;
import com.sep490.bms.dto.request.UpdateProfileRequest;
import com.sep490.bms.dto.request.UpdateStatusRequest;
import com.sep490.bms.dto.request.VerifyEmailRequest;
import com.sep490.bms.entity.account.Account;
import com.sep490.bms.entity.account.AccountStatus;
import com.sep490.bms.entity.account.OtpPurpose;
import com.sep490.bms.entity.account.OtpRequest;
import com.sep490.bms.entity.account.Role;
import com.sep490.bms.repository.account.AccountRepository;
import com.sep490.bms.repository.account.OtpRequestRepository;
import com.sep490.bms.security.JwtTokenProvider;

/**
 * Kiểm thử tích hợp các API tài khoản, quyền truy cập công khai và quyền thao tác trong đội.
 */
@SpringBootTest
@Transactional
class AuthAndUserApiTests {

    @org.springframework.test.context.bean.override.mockito.MockitoBean
    private com.sep490.bms.service.integration.EmailService emailService;

    private MockMvc mockMvc;

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private AccountRepository accountRepository;

    @Autowired
    private OtpRequestRepository otpRequestRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired private com.sep490.bms.repository.location.LocationRepository locationRepository;
    @Autowired private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;
    @Autowired private jakarta.persistence.EntityManager entityManager;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders
                .webAppContextSetup(context)
                .apply(springSecurity())
                .build();
    }

    @Test
    void testAuthAndUserFlow() throws Exception {
        String uniqueSuffix = UUID.randomUUID().toString().substring(0, 8);
        String testEmail = "test_" + uniqueSuffix + "@example.com";
        String testPhone = "098" + (int)(1000000 + Math.random() * 9000000);
        String password = "Password123@";

        // 1. POST /api/auth/register
        RegisterRequest registerReq = RegisterRequest.builder()
                .email(testEmail)
                .username("player_" + uniqueSuffix)
                .phone(testPhone)
                .password(password)
                .fullName("Nguyễn Văn Test")
                .build();

        mockMvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(registerReq)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.success").value(true));

        // Retrieve OTP request
        OtpRequest otpReq = otpRequestRepository
                .findTopByEmailAndPurposeAndUsedAtIsNullOrderByCreatedAtDesc(testEmail, OtpPurpose.REGISTER)
                .orElseThrow();
        assertThat(otpReq).isNotNull();

        // 2. POST /api/auth/verify-email
        otpReq.setCodeHash(passwordEncoder.encode("123456"));
        otpRequestRepository.save(otpReq);

        VerifyEmailRequest verifyReq = VerifyEmailRequest.builder()
                .email(testEmail)
                .otp("123456")
                .build();

        MvcResult verifyResult = mockMvc.perform(post("/api/auth/verify-email")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(verifyReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.token").isNotEmpty())
                .andReturn();

        JsonNode verifyNode = objectMapper.readTree(verifyResult.getResponse().getContentAsString());
        String playerToken = verifyNode.get("data").get("token").asText();

        // 3. POST /api/auth/login
        LoginRequest loginReq = LoginRequest.builder()
                .email(testEmail)
                .password(password)
                .build();

        mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(loginReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.token").isNotEmpty());

        // Move the first request outside the resend cooldown without sleeping.
        jdbcTemplate.update("UPDATE otp_request SET created_at = ? WHERE id = ?",
                java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().minusMinutes(2)), otpReq.getId());

        // 4. POST /api/auth/resend-otp
        ResendOtpRequest resendReq = ResendOtpRequest.builder()
                .email(testEmail)
                .purpose(OtpPurpose.RESET_PASSWORD)
                .build();

        mockMvc.perform(post("/api/auth/resend-otp")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(resendReq)))
                .andExpect(status().isOk());

        // 5. POST /api/auth/forgot-password
        ForgotPasswordRequest forgotReq = ForgotPasswordRequest.builder()
                .email(testEmail)
                .build();

        mockMvc.perform(post("/api/auth/forgot-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(forgotReq)))
                .andExpect(status().isTooManyRequests());

        // 6. POST /api/auth/reset-password
        OtpRequest resetOtp = otpRequestRepository
                .findTopByEmailAndPurposeAndUsedAtIsNullOrderByCreatedAtDesc(testEmail, OtpPurpose.RESET_PASSWORD)
                .orElseThrow();
        resetOtp.setCodeHash(passwordEncoder.encode("654321"));
        otpRequestRepository.save(resetOtp);

        String newPassword = "NewPassword123@";
        ResetPasswordRequest resetPassReq = ResetPasswordRequest.builder()
                .email(testEmail)
                .otp("654321")
                .newPassword(newPassword)
                .build();

        mockMvc.perform(post("/api/auth/reset-password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(resetPassReq)))
                .andExpect(status().isOk());

        // Login with new password
        loginReq.setPassword(newPassword);
        MvcResult reLoginResult = mockMvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(loginReq)))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode reLoginNode = objectMapper.readTree(reLoginResult.getResponse().getContentAsString());
        playerToken = reLoginNode.get("data").get("token").asText();

        // 7. POST /api/auth/logout
        mockMvc.perform(post("/api/auth/logout").header("Authorization", "Bearer " + playerToken))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/users/me").header("Authorization", "Bearer " + playerToken))
                .andExpect(status().isUnauthorized());
        playerToken = jwtTokenProvider.generateToken(accountRepository.findByEmail(testEmail).orElseThrow());

        // 8. GET /api/users/me
        mockMvc.perform(get("/api/users/me")
                        .header("Authorization", "Bearer " + playerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.email").value(testEmail));

        // 9. PATCH /api/users/me
        UpdateProfileRequest updateProfileReq = UpdateProfileRequest.builder()
                .fullName("Nguyễn Văn Updated")
                .skillLevel("Trung bình")
                .build();

        mockMvc.perform(patch("/api/users/me")
                        .header("Authorization", "Bearer " + playerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(updateProfileReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fullName").value("Nguyễn Văn Updated"))
                .andExpect(jsonPath("$.data.skillLevel").value("Trung bình"));

        for (String invalid : java.util.List.of("", "Tự do")) {
            mockMvc.perform(patch("/api/users/me")
                            .header("Authorization", "Bearer " + playerToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(UpdateProfileRequest.builder().skillLevel(invalid).build())))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors.skillLevel").exists());
        }
        mockMvc.perform(patch("/api/users/me")
                        .header("Authorization", "Bearer " + playerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(UpdateProfileRequest.builder().fullName("Nguyễn Văn An").build())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.skillLevel").value("Trung bình"));

        // Setup Owner & Admin accounts for testing Staff and Admin endpoints
        Account owner = fixtureAccount("owner_" + uniqueSuffix, Role.OWNER);
        String ownerToken = jwtTokenProvider.generateToken(owner);
        Account admin = fixtureAccount("admin_" + uniqueSuffix, Role.ADMIN);
        String adminToken = jwtTokenProvider.generateToken(admin);
        var location = fixtureLocation(owner);
        fixtureLocation(owner); // Regression: an owner may own more than one location.

        // 10. GET /api/owner/staff-members (as Owner)
        mockMvc.perform(get("/api/owner/staff-members")
                        .header("Authorization", "Bearer " + ownerToken)
                        .header("X-Location-Id", location.getId()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        // 11. POST /api/owner/staff-members (as Owner)
        String staffEmail = "staff_" + uniqueSuffix + "@example.com";
        CreateStaffRequest createStaffReq = CreateStaffRequest.builder()
                .username("staff_" + uniqueSuffix)
                .fullName("Nhân Viên")
                .password("Staff123@")
                .build();

        MvcResult createStaffResult = mockMvc.perform(post("/api/owner/staff-members")
                        .header("Authorization", "Bearer " + ownerToken)
                        .header("X-Location-Id", location.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(createStaffReq)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.username").value("staff_" + uniqueSuffix))
                .andReturn();

        JsonNode staffNode = objectMapper.readTree(createStaffResult.getResponse().getContentAsString());
        long createdStaffId = staffNode.get("data").get("id").asLong();

        // 12. PATCH /api/owner/staff-members/{id}/status (as Owner)
        UpdateStatusRequest updateStaffStatusReq = UpdateStatusRequest.builder()
                .status("DISABLED")
                .build();

        mockMvc.perform(patch("/api/owner/staff-members/" + createdStaffId + "/status")
                        .header("Authorization", "Bearer " + ownerToken)
                        .header("X-Location-Id", location.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(updateStaffStatusReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("DISABLED"));

        // 13. GET /api/admin/accounts (as Admin)
        mockMvc.perform(get("/api/admin/accounts?page=0&size=10")
                        .header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content").isArray())
                .andExpect(jsonPath("$.data.totalElements").isNumber());

        // 14. Admin lock/unlock must not reactivate Staff already deactivated under FR07.
        UpdateStatusRequest updateAccountStatusReq = UpdateStatusRequest.builder()
                .status("LOCKED")
                .reason("Khóa thử nghiệm")
                .build();

        mockMvc.perform(patch("/api/admin/accounts/" + createdStaffId + "/status")
                        .header("Authorization", "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(updateAccountStatusReq)))
                .andExpect(status().isBadRequest());
        assertThat(accountRepository.findById(createdStaffId).orElseThrow().getStatus()).isEqualTo(AccountStatus.DISABLED);

        // An Owner cannot manage staff through another location's scope.
        var foreignLocation = fixtureLocation(fixtureAccount("other_" + uniqueSuffix, Role.OWNER));
        mockMvc.perform(get("/api/owner/staff-members").header("Authorization", "Bearer " + ownerToken)
                .header("X-Location-Id", foreignLocation.getId())).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/owner/locations/" + foreignLocation.getId() + "/courts")
                .header("Authorization", "Bearer " + ownerToken)).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/owner/staff-members").header("Authorization", "Bearer " + ownerToken))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/owner/staff-members").header("Authorization", "Bearer " + ownerToken)
                .header("X-Location-Id", "bad")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/admin/accounts").header("Authorization", "Bearer " + playerToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/owner/vouchers").header("Authorization", "Bearer " + playerToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/admin/accounts?sortBy=missing").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/admin/accounts?role=invalid").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/admin/accounts?status=invalid").header("Authorization", "Bearer " + adminToken))
                .andExpect(status().isBadRequest());
        mockMvc.perform(patch("/api/owner/staff-members/" + createdStaffId + "/status")
                .header("Authorization", "Bearer " + ownerToken).header("X-Location-Id", location.getId())
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"ACTIVE\"}"))
                .andExpect(status().isBadRequest());
        var secondAdmin = fixtureAccount("admin2_" + uniqueSuffix, Role.ADMIN);
        mockMvc.perform(patch("/api/admin/accounts/" + secondAdmin.getId() + "/status")
                .header("Authorization", "Bearer " + adminToken).contentType(MediaType.APPLICATION_JSON)
                .content("{\"status\":\"LOCKED\"}")).andExpect(status().isBadRequest());

        // Separate password endpoint and immutable profile phone.
        mockMvc.perform(post("/api/users/me/password").header("Authorization", "Bearer " + playerToken)
                .contentType(MediaType.APPLICATION_JSON).content("{\"currentPassword\":\"wrong\",\"newPassword\":\"Changed123\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.message").value("Mật khẩu hiện tại không chính xác (MSG113)"));
        mockMvc.perform(post("/api/users/me/password").header("Authorization", "Bearer " + playerToken)
                .contentType(MediaType.APPLICATION_JSON).content("{\"currentPassword\":\"NewPassword123@\",\"newPassword\":\"Changed123\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.message").value("Đổi mật khẩu thành công (MSG114)"));
        mockMvc.perform(get("/api/users/me").header("Authorization", "Bearer " + playerToken))
                .andExpect(status().isUnauthorized());
        playerToken = jwtTokenProvider.generateToken(accountRepository.findByEmail(testEmail).orElseThrow());
        mockMvc.perform(patch("/api/users/me").header("Authorization", "Bearer " + playerToken)
                .contentType(MediaType.APPLICATION_JSON).content("{\"phone\":\"0123456789\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.phone").value(testPhone));

        mockMvc.perform(patch("/api/owner/staff-members/" + createdStaffId + "/status")
                .header("Authorization", "Bearer " + ownerToken).header("X-Location-Id", location.getId())
                .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"LOCKED\"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/owner/staff-members/" + createdStaffId + "/password")
                .header("Authorization", "Bearer " + ownerToken).header("X-Location-Id", location.getId())
                .contentType(MediaType.APPLICATION_JSON).content("{\"newPassword\":\"ResetStaff123\"}"))
                .andExpect(status().isOk());
        Account staff = accountRepository.findById(createdStaffId).orElseThrow();
        assertThat(passwordEncoder.matches("ResetStaff123", staff.getPasswordHash())).isTrue();
        staff.setStatus(AccountStatus.ACTIVE);
        accountRepository.saveAndFlush(staff);
        String staffToken = jwtTokenProvider.generateToken(staff);
        mockMvc.perform(post("/api/users/me/password").header("Authorization", "Bearer " + staffToken)
                .contentType(MediaType.APPLICATION_JSON).content("{\"currentPassword\":\"ResetStaff123\",\"newPassword\":\"Changed123\"}"))
                .andExpect(status().isForbidden());
        location.setStatus("LOCKED");
        location.setLockedAt(java.time.LocalDateTime.now());
        locationRepository.saveAndFlush(location);
        mockMvc.perform(get("/api/users/me").header("Authorization", "Bearer " + staffToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(new LoginRequest(staff.getUsername(), "ResetStaff123"))))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/owner/staff-members").header("Authorization", "Bearer " + ownerToken)
                .header("X-Location-Id", location.getId())).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/owner/exports").header("Authorization", "Bearer " + ownerToken)
                .header("X-Location-Id", location.getId())).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"));
    }

    @Test
    void publicReadsAndSwaggerAreAccessibleButWritesRequireAuthentication() throws Exception {
        mockMvc.perform(get("/api/locations")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data").isArray());
        mockMvc.perform(get("/api/locations/abc")).andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/courts/9223372036854775807")).andExpect(status().isNotFound());
        mockMvc.perform(get("/api/courts/9223372036854775807/reviews")).andExpect(status().isNotFound());
        mockMvc.perform(get("/api/matches")).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.content").isArray());
        mockMvc.perform(get("/api/matches/9223372036854775807")).andExpect(status().isNotFound());
        mockMvc.perform(get("/api/users/me")).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/matches")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/matches/1/join-requests")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/v3/api-docs")).andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/owner/staff-members']").exists())
                .andExpect(jsonPath("$.paths['/api/users/me/password']").exists())
                .andExpect(jsonPath("$.paths['/api/admin/vouchers/{id}/disable']").doesNotExist())
                .andExpect(jsonPath("$.paths['/api/owner/vouchers/{id}/stop']").exists())
                .andExpect(jsonPath("$.paths['/api/owner/refunds']").exists())
                .andExpect(jsonPath("$.paths['/api/bookings/summary']").exists())
                .andExpect(jsonPath("$.paths['/api/booking-quotes']").doesNotExist())
                .andExpect(jsonPath("$.paths['/api/bookings/{id}/apply-voucher']").doesNotExist())
                .andExpect(jsonPath("$.paths['/api/bookings/{id}/apply-points']").doesNotExist())
                .andExpect(jsonPath("$.paths['/api/staff']").doesNotExist());
        mockMvc.perform(get("/swagger-ui")).andExpect(status().is3xxRedirection());
    }

    @Test
    void ownerCanUpdateOwnNameWithoutChangingIdentityAndRecordsAudit() throws Exception {
        Account owner = fixtureAccount("owner_" + UUID.randomUUID().toString().substring(0, 8), Role.OWNER);
        String username = owner.getUsername();
        String email = owner.getEmail();
        String phone = owner.getPhone();
        String token = jwtTokenProvider.generateToken(owner);

        mockMvc.perform(patch("/api/users/me").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"fullName\":\"Nguyễn Văn Chủ\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fullName").value("Nguyễn Văn Chủ"));
        entityManager.flush();
        entityManager.clear();
        Account saved = accountRepository.findById(owner.getId()).orElseThrow();
        assertThat(saved.getFullName()).isEqualTo("Nguyễn Văn Chủ");
        assertThat(saved.getUsername()).isEqualTo(username);
        assertThat(saved.getEmail()).isEqualTo(email);
        assertThat(saved.getPhone()).isEqualTo(phone);
        assertThat(saved.getRole()).isEqualTo(Role.OWNER);
        assertThat(saved.getSkillLevel()).isNull();
        assertThat(jdbcTemplate.queryForObject(
                "select count(*) from account_audit where actor_id=? and target_account_id=? and action='PROFILE_UPDATED'",
                Integer.class, owner.getId(), owner.getId())).isEqualTo(1);
        mockMvc.perform(get("/api/users/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fullName").value("Nguyễn Văn Chủ"));
    }

    @Test
    void ownerProfileRejectsInvalidNameAndPlayerOnlySkillWithoutPartialUpdate() throws Exception {
        Account owner = fixtureAccount("owner_" + UUID.randomUUID().toString().substring(0, 8), Role.OWNER);
        String token = jwtTokenProvider.generateToken(owner);
        String originalName = owner.getFullName();
        for (String body : new String[] {
                "{\"fullName\":\"An123\"}",
                "{\"fullName\":\"Nguyễn Văn Chủ\",\"skillLevel\":\"Khá\"}" }) {
            mockMvc.perform(patch("/api/users/me").header("Authorization", "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest());
        }
        entityManager.clear();
        Account saved = accountRepository.findById(owner.getId()).orElseThrow();
        assertThat(saved.getFullName()).isEqualTo(originalName);
        assertThat(saved.getSkillLevel()).isNull();
    }

    @Test
    void profileUpdatesStillRejectGuestsStaffAndAdmins() throws Exception {
        String body = "{\"fullName\":\"Nguyễn Văn An\"}";
        mockMvc.perform(patch("/api/users/me").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
        for (Role role : new Role[] { Role.STAFF, Role.ADMIN }) {
            String username = "denied_" + UUID.randomUUID().toString().substring(0, 8);
            Account account;
            if (role == Role.STAFF) {
                Account owner = fixtureAccount("owner_" + UUID.randomUUID().toString().substring(0, 8), Role.OWNER);
                account = accountRepository.saveAndFlush(Account.builder().username(username)
                        .fullName("Nhân Viên Thử").passwordHash(passwordEncoder.encode("Password123"))
                        .role(Role.STAFF).status(AccountStatus.ACTIVE)
                        .locationId(fixtureLocation(owner).getId()).build());
            } else {
                account = fixtureAccount(username, role);
            }
            mockMvc.perform(patch("/api/users/me")
                    .header("Authorization", "Bearer " + jwtTokenProvider.generateToken(account))
                    .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isForbidden());
        }
    }

    @Test
    void profileValidationIdentifiesTheFieldAndBrokenRule() throws Exception {
        Account player = fixtureAccount("player_" + UUID.randomUUID().toString().substring(0, 8), Role.PLAYER);
        String token = jwtTokenProvider.generateToken(player);
        for (String name : new String[] { "A", "A".repeat(51) }) {
            mockMvc.perform(patch("/api/users/me").header("Authorization", "Bearer " + token)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(objectMapper.writeValueAsString(UpdateProfileRequest.builder().fullName(name).build())))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors.fullName").value("Họ và tên phải có từ 2 đến 50 ký tự"));
        }
        mockMvc.perform(patch("/api/users/me").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"fullName\":\"An123\",\"skillLevel\":\"Sai\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.fullName").value("Họ và tên chỉ được chứa chữ và khoảng trắng, không chứa số hoặc ký tự đặc biệt"))
                .andExpect(jsonPath("$.errors.skillLevel").value("Trình độ chơi phải là Mới chơi, Trung bình, Khá hoặc Nâng cao"));
    }

    @Test
    void incorrectCurrentPasswordReturnsAnErrorForItsInput() throws Exception {
        Account owner = fixtureAccount("owner_" + UUID.randomUUID().toString().substring(0, 8), Role.OWNER);
        mockMvc.perform(post("/api/users/me/password")
                .header("Authorization", "Bearer " + jwtTokenProvider.generateToken(owner))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"Wrong12345\",\"newPassword\":\"Changed123\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.currentPassword").value("Mật khẩu hiện tại không đúng. Vui lòng nhập lại."));
        assertThat(passwordEncoder.matches("Password123", owner.getPasswordHash())).isTrue();
    }

    @Test
    void passwordFormsIdentifyInvalidInputsAndRejectUnchangedPassword() throws Exception {
        Account owner = fixtureAccount("owner_" + UUID.randomUUID().toString().substring(0, 8), Role.OWNER);
        String token = jwtTokenProvider.generateToken(owner);
        mockMvc.perform(post("/api/users/me/password").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).content("{\"currentPassword\":\"\",\"newPassword\":\"abc\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.currentPassword").value("Vui lòng nhập mật khẩu hiện tại"))
                .andExpect(jsonPath("$.errors.newPassword").value("Mật khẩu mới phải có 8–32 ký tự, có chữ và số, không chứa khoảng trắng"));
        mockMvc.perform(post("/api/auth/reset-password").contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"test@example.test\",\"otp\":\"123456\",\"newPassword\":\"abc\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.newPassword").value("Mật khẩu mới phải có 8–32 ký tự, có chữ và số, không chứa khoảng trắng"));
        mockMvc.perform(post("/api/users/me/password").header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"Password123\",\"newPassword\":\"Password123\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.newPassword").value("Mật khẩu mới phải khác mật khẩu hiện tại."));
        entityManager.clear();
        Account saved = accountRepository.findById(owner.getId()).orElseThrow();
        assertThat(passwordEncoder.matches("Password123", saved.getPasswordHash())).isTrue();
        assertThat(saved.getTokenVersion()).isEqualTo(owner.getTokenVersion());
    }

    private Account fixtureAccount(String username, Role role) {
        return accountRepository.saveAndFlush(Account.builder().username(username).email(username + "@example.com")
                .phone("09" + (10000000 + new java.security.SecureRandom().nextInt(90000000)))
                .fullName("Người Kiểm Thử").passwordHash(passwordEncoder.encode("Password123"))
                .role(role).status(AccountStatus.ACTIVE).build());
    }

    @Test
    void mergedEntitiesCanReadTheExistingSchema() {
        var entities = entityManager.getMetamodel().getEntities();
        // 42 entity: F2 thêm LocationSlotSetting (cấu hình slot theo địa điểm, UC08),
        // OperatorPaymentInfo (thông tin chuyển khoản của bên vận hành, FR127, D168)
        // CourtExpansion (yêu cầu mua thêm sân, D173), ServiceRenewal (yêu cầu gia hạn dịch vụ)
        // và ComplaintEvidence (ảnh minh chứng khiếu nại, D184).
        assertThat(entities).hasSize(42);
        for (var entity : entities) {
            entityManager.createQuery("select e from " + entity.getName() + " e", entity.getJavaType())
                    .setMaxResults(1).getResultList();
        }
    }

    @Test
    void mergedTeamApisCreateJoinAndApproveWithCaptainAuthorization() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        Account captain = fixtureAccount("captain_" + suffix, Role.PLAYER);
        Account applicant = fixtureAccount("member_" + suffix, Role.PLAYER);
        String captainToken = jwtTokenProvider.generateToken(captain);
        String applicantToken = jwtTokenProvider.generateToken(applicant);
        // FR91 (D165): tạo đội phải chọn trình độ của đội.
        mockMvc.perform(post("/api/teams").header("Authorization", "Bearer " + captainToken)
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Team " + suffix + "\"}"))
                .andExpect(status().isBadRequest());
        var created = mockMvc.perform(post("/api/teams").header("Authorization", "Bearer " + captainToken)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Team " + suffix + "\",\"skillLevel\":\"Khá\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.memberCount").value(1))
                .andExpect(jsonPath("$.data.skillLevel").value("Khá")).andReturn();
        long teamId = objectMapper.readTree(created.getResponse().getContentAsString()).at("/data/id").asLong();
        // FR92: hồ sơ người xin chưa có trình độ thì phải chọn khi gửi yêu cầu.
        var joined = mockMvc.perform(post("/api/teams/" + teamId + "/join-requests")
                .header("Authorization", "Bearer " + applicantToken).contentType(MediaType.APPLICATION_JSON)
                .content("{\"phoneConsent\":true,\"skillLevel\":\"Trung bình\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.data.status").value("PENDING"))
                .andExpect(jsonPath("$.data.skillLevel").value("Trung bình")).andReturn();
        long requestId = objectMapper.readTree(joined.getResponse().getContentAsString()).at("/data/id").asLong();
        mockMvc.perform(post("/api/team-join-requests/" + requestId + "/approve")
                .header("Authorization", "Bearer " + applicantToken)).andExpect(status().isForbidden());
        mockMvc.perform(post("/api/team-join-requests/" + requestId + "/approve")
                .header("Authorization", "Bearer " + captainToken)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("APPROVED"));
        mockMvc.perform(get("/api/teams/" + teamId + "/members")
                .header("Authorization", "Bearer " + applicantToken)).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2));
    }

    private com.sep490.bms.entity.location.Location fixtureLocation(Account owner) {
        return locationRepository.saveAndFlush(com.sep490.bms.entity.location.Location.builder().ownerId(owner.getId())
                .name("Địa điểm kiểm thử").address("Hà Nội").contactPhone("0987654321")
                .latitude(java.math.BigDecimal.ONE).longitude(java.math.BigDecimal.ONE).build());
    }
}
