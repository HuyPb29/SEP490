package com.sep490.bms.service.account;

import com.sep490.bms.service.integration.EmailService;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sep490.bms.dto.account.LoginResponse;
import com.sep490.bms.dto.account.RegistrationResponse;
import com.sep490.bms.dto.account.UserDto;
import com.sep490.bms.dto.request.ForgotPasswordRequest;
import com.sep490.bms.dto.request.LoginRequest;
import com.sep490.bms.dto.request.RegisterRequest;
import com.sep490.bms.dto.request.ResendOtpRequest;
import com.sep490.bms.dto.request.ResetPasswordRequest;
import com.sep490.bms.dto.request.VerifyEmailRequest;
import com.sep490.bms.dto.request.ValidationRules;
import com.sep490.bms.entity.account.Account;
import com.sep490.bms.entity.account.AccountAuditAction;
import com.sep490.bms.entity.account.AccountStatus;
import com.sep490.bms.entity.account.OtpPurpose;
import com.sep490.bms.entity.account.OtpRequest;
import com.sep490.bms.entity.account.Role;
import com.sep490.bms.exception.AppException;
import com.sep490.bms.exception.InvalidOtpException;
import com.sep490.bms.repository.account.AccountRepository;
import com.sep490.bms.repository.location.LocationRepository;
import com.sep490.bms.repository.account.OtpRequestRepository;
import com.sep490.bms.security.JwtTokenProvider;
import com.sep490.bms.security.UserPrincipal;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Xử lý đăng ký và OTP, đăng nhập, thu hồi phiên và khôi phục mật khẩu.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class AuthService {

    private static final Pattern USERNAME_PATTERN = Pattern.compile(ValidationRules.USERNAME);
    private static final int OTP_EXPIRY_MINUTES = 10;
    private static final int MAX_FAILED_ATTEMPTS = 5;

    private final AccountRepository accountRepository;
    private final OtpRequestRepository otpRequestRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtTokenProvider jwtTokenProvider;
    private final EmailService emailService;
    private final LocationRepository locationRepository;
    private final ObjectMapper objectMapper;
    private final OtpLockService otpLock;
    private final AccountAuditService audit;
    private final SecureRandom secureRandom = new SecureRandom();

    /**
     * F1/UC01 — Đăng ký gồm hai giao dịch HTTP: register giữ thông tin chờ, verifyEmail mới tạo Account.
     * DTO đã kiểm hình dạng đầu vào; service còn kiểm trùng với tài khoản và yêu cầu đang chờ.
     * Khóa email rồi số điện thoại giúp hai request đồng thời không cùng vượt qua bước kiểm tra.
     * Transaction gộp thay đổi DB; gửi email là tác động bên ngoài, không thể thu hồi thư bằng rollback DB.
     */
    @Transactional
    public RegistrationResponse register(RegisterRequest request) {
        String email = request.getEmail().trim().toLowerCase();
        otpLock.acquire(email);
        String phone = request.getPhone().trim();
        otpLock.acquire("phone:" + phone);
        if (otpRequestRepository.countActiveReservations(email, phone, LocalDateTime.now(), 0) > 0) {
            throw new AppException("Email hoặc số điện thoại đang chờ xác thực. Vui lòng xác thực, gửi lại OTP hoặc chờ hết 10 phút", HttpStatus.CONFLICT);
        }

        if (accountRepository.existsByEmail(email)) {
            String message = "Email này đã được dùng cho một tài khoản khác. (MSG09)";
            throw new AppException(message, HttpStatus.BAD_REQUEST, Map.of("email", message));
        }
        if (accountRepository.existsByPhone(phone)) {
            String message = "Số điện thoại này đã được dùng. (MSG112)";
            throw new AppException(message, HttpStatus.BAD_REQUEST, Map.of("phone", message));
        }

        String username = request.getUsername();
        if (username == null || !USERNAME_PATTERN.matcher(username).matches()) {
            throw new AppException(ValidationRules.USERNAME_MESSAGE);
        }
        if (accountRepository.existsByUsername(username)) {
            String message = "Tên đăng nhập này đã được dùng. (MSG112)";
            throw new AppException(message, HttpStatus.BAD_REQUEST, Map.of("username", message));
        }
        checkOtpLimit(email);

        String otpCode = generateOtpCode();
        String codeHash = passwordEncoder.encode(otpCode);

        // Chỉ lưu hash mật khẩu và hash OTP. pendingData là JSON tạm, chưa phải một tài khoản đăng nhập.
        // Mật khẩu/OTP rõ chỉ phục vụ xử lý hiện tại; không đưa chúng vào log hoặc response.
        Map<String, String> pendingData = new HashMap<>();
        pendingData.put("email", email);
        pendingData.put("phone", phone);
        pendingData.put("fullName", RegisterRequest.normalizeFullName(request.getFullName()));
        pendingData.put("username", username);
        pendingData.put("passwordHash", passwordEncoder.encode(request.getPassword()));

        String pendingJson;
        try {
            pendingJson = objectMapper.writeValueAsString(pendingData);
        } catch (Exception e) {
            throw new AppException("Lỗi xử lý dữ liệu đăng ký: " + e.getMessage());
        }

        OtpRequest otpRequest = OtpRequest.builder()
                .email(email)
                .purpose(OtpPurpose.REGISTER)
                .codeHash(codeHash)
                .pendingData(pendingJson)
                .failedAttempts(0)
                .expiresAt(LocalDateTime.now().plusMinutes(OTP_EXPIRY_MINUTES))
                .build();

        otpRequestRepository.invalidateUnused(email, OtpPurpose.REGISTER, LocalDateTime.now());
        otpRequestRepository.save(otpRequest);

        emailService.sendVerificationOtp(email, otpCode);

        return new RegistrationResponse(email, username, "Mã xác thực đã được gửi tới email của bạn (MSG08).");
    }

    /**
     * OTP đúng: đánh dấu đã dùng → đọc dữ liệu chờ → kiểm trùng lần cuối → tạo PLAYER → phát JWT.
     * noRollbackFor rất quan trọng: OTP sai vẫn phải COMMIT failedAttempts; hết hạn vẫn phải xóa pending.
     * Nếu rollback mọi exception, người nhập sai sẽ không bị tăng số lần thử trong DB.
     * Response có JWT nhưng AuthPage hiện chuyển về đăng nhập, không tự lưu phiên ở bước xác thực này.
     */
    @Transactional(noRollbackFor = InvalidOtpException.class)
    public LoginResponse verifyEmail(VerifyEmailRequest request) {
        String email = request.getEmail().trim().toLowerCase();
        otpLock.acquire(email);
        String otp = request.getOtp().trim();

        OtpRequest otpRequest = otpRequestRepository
                .findTopByEmailAndPurposeAndUsedAtIsNullOrderByCreatedAtDesc(email, OtpPurpose.REGISTER)
                .orElseThrow(() -> new AppException("Mã xác minh đã hết hạn. Vui lòng đăng ký lại. (MSG96)"));

        if (!otpRequest.getExpiresAt().isAfter(LocalDateTime.now())) {
            otpRequest.setPendingData(null);otpRequest.setUsedAt(LocalDateTime.now());
            otpRequestRepository.discardRegistration(email,LocalDateTime.now());
            throw new InvalidOtpException("Mã xác minh đã hết hạn. Vui lòng đăng ký lại. (MSG96)");
        }

        if (otpRequest.getFailedAttempts() >= MAX_FAILED_ATTEMPTS) {
            throw new AppException("Mã xác minh đã hết hạn. Vui lòng gửi mã mới. (MSG96)");
        }

        if (!passwordEncoder.matches(otp, otpRequest.getCodeHash())) {
            int attempts = otpRequest.getFailedAttempts() + 1;
            otpRequest.setFailedAttempts(attempts);
            otpRequestRepository.save(otpRequest);
            if (attempts == MAX_FAILED_ATTEMPTS) {
                throw new InvalidOtpException("Mã xác minh đã hết hạn. Vui lòng gửi mã mới. (MSG96)");
            }
            throw new InvalidOtpException(incorrectOtp(attempts));
        }

        otpRequest.setUsedAt(LocalDateTime.now());
        otpRequestRepository.save(otpRequest);

        Map<String, String> pendingData;
        try {
            pendingData = objectMapper.readValue(otpRequest.getPendingData(), new TypeReference<>() {});
        } catch (Exception e) {
            throw new AppException("Không thể đọc dữ liệu đăng ký đang chờ: " + e.getMessage());
        }

        String username = pendingData.get("username");
        if (username == null || !USERNAME_PATTERN.matcher(username).matches()) {
            otpRequest.setPendingData(null);
            otpRequestRepository.discardRegistration(email, LocalDateTime.now());
            throw new InvalidOtpException(ValidationRules.USERNAME_MESSAGE + ". Vui lòng đăng ký lại");
        }
        otpLock.acquire("phone:" + pendingData.get("phone"));
        if (accountRepository.existsByEmail(email)) {
            throw new AppException("Tài khoản với email này đã tồn tại");
        }
        if (accountRepository.existsByUsername(username)) {
            throw new AppException("Tên đăng nhập đã tồn tại. Vui lòng đăng ký lại (DR22)");
        }

        if (accountRepository.existsByPhone(pendingData.get("phone"))) {
            throw new AppException("Số điện thoại đã được sử dụng bởi tài khoản khác", HttpStatus.BAD_REQUEST,
                    Map.of("phone", "Số điện thoại đã được sử dụng"));
        }
        otpRequest.setPendingData(null);
        otpRequestRepository.discardRegistration(email, LocalDateTime.now());

        Account account = Account.builder()
                .username(username)
                .email(pendingData.get("email"))
                .phone(pendingData.get("phone"))
                .fullName(RegisterRequest.normalizeFullName(pendingData.get("fullName")))
                .passwordHash(pendingData.get("passwordHash"))
                .role(Role.PLAYER)
                .status(AccountStatus.ACTIVE)
                .locationId(null)
                .build();

        Account saved = accountRepository.save(account);
        audit.record(saved.getId(), saved.getRole(), saved, AccountAuditAction.REGISTER_VERIFIED, null, null);

        String token = jwtTokenProvider.generateToken(saved);

        return LoginResponse.builder()
                .token(token)
                .tokenType("Bearer")
                .user(UserDto.fromEntity(saved))
                .build();
    }

    /**
     * REGISTER chỉ gửi lại khi dữ liệu đăng ký còn hiệu lực, giữ nguyên hạn đăng ký ban đầu.
     * RESET_PASSWORD tạo mã cho tài khoản ACTIVE và không phải STAFF; mã mới vô hiệu mã cũ.
     * Cả hai dùng checkOtpLimit ở server, nên tải lại trang FE không làm mất giới hạn gửi.
     */
    @Transactional(noRollbackFor = InvalidOtpException.class)
    public void resendOtp(ResendOtpRequest request) {
        String email = request.getEmail().trim().toLowerCase();
        otpLock.acquire(email);
        OtpPurpose purpose = request.getPurpose();

        if (purpose == OtpPurpose.REGISTER) {
            OtpRequest latest = otpRequestRepository
                    .findTopByEmailAndPurposeAndUsedAtIsNullOrderByCreatedAtDesc(email, OtpPurpose.REGISTER)
                    .orElseThrow(() -> new AppException("Mã xác minh đã hết hạn. Vui lòng đăng ký lại. (MSG96)"));
            if(!latest.getExpiresAt().isAfter(LocalDateTime.now()) || latest.getPendingData()==null) {
                latest.setPendingData(null);latest.setUsedAt(LocalDateTime.now());
                otpRequestRepository.discardRegistration(email,LocalDateTime.now());
                throw new InvalidOtpException("Mã xác minh đã hết hạn. Vui lòng đăng ký lại. (MSG96)");
            }

            if (accountRepository.existsByEmail(email)) {
                throw new AppException("Tài khoản với email này đã được kích hoạt");
            }

            String reservedPhone;
            try {
                reservedPhone = objectMapper.readValue(latest.getPendingData(), new TypeReference<Map<String, String>>() {}).get("phone");
            } catch (Exception ex) {
                throw new AppException("Không thể đọc dữ liệu đăng ký đang chờ");
            }
            otpLock.acquire("phone:" + reservedPhone);
            if (accountRepository.existsByPhone(reservedPhone)
                    || otpRequestRepository.countActiveReservations(email, reservedPhone, LocalDateTime.now(), 1) > 0) {
                throw new AppException("Số điện thoại đã được sử dụng hoặc đang chờ xác thực bởi yêu cầu khác", HttpStatus.CONFLICT);
            }

            checkOtpLimit(email);
            String newOtp = generateOtpCode();
            String codeHash = passwordEncoder.encode(newOtp);

            OtpRequest newOtpRequest = OtpRequest.builder()
                    .email(email)
                    .purpose(OtpPurpose.REGISTER)
                    .codeHash(codeHash)
                    .pendingData(latest.getPendingData())
                    .failedAttempts(0)
                    // Giữ hạn cũ: bấm gửi lại không được kéo dài reservation email/SĐT thêm 10 phút.
                    .expiresAt(latest.getExpiresAt())
                    .build();

            latest.setPendingData(null);
            otpRequestRepository.invalidateUnused(email, purpose, LocalDateTime.now());
            otpRequestRepository.save(newOtpRequest);
            emailService.sendVerificationOtp(email, newOtp);
        } else if (purpose == OtpPurpose.RESET_PASSWORD) {
            accountRepository.findByEmail(email).ifPresent(account -> {
                if (account.getStatus() == AccountStatus.ACTIVE && account.getRole() != Role.STAFF) {
                    checkOtpLimit(email);
                    String newOtp = generateOtpCode();
                    String codeHash = passwordEncoder.encode(newOtp);

                    OtpRequest newOtpRequest = OtpRequest.builder()
                            .email(email)
                            .purpose(OtpPurpose.RESET_PASSWORD)
                            .codeHash(codeHash)
                            .failedAttempts(0)
                            .expiresAt(LocalDateTime.now().plusMinutes(OTP_EXPIRY_MINUTES))
                            .build();

                    otpRequestRepository.invalidateUnused(email, purpose, LocalDateTime.now());
                    otpRequestRepository.save(newOtpRequest);
                    emailService.sendPasswordResetOtp(email, newOtp);
                }
            });
        }
    }

    /**
     * F1/UC02 — Trường email trong LoginRequest nhận cả username và email.
     * Đọc Account kèm khóa ghi để các lần đăng nhập sai đồng thời không ghi đè bộ đếm của nhau.
     * Sai 5 lần khi ACTIVE → khóa tạm 10 phút và thu hồi token; exception sai mật khẩu vẫn commit bộ đếm.
     * Đúng mật khẩu còn phải qua kiểm trạng thái tài khoản/địa điểm Staff rồi mới nhận JWT và UserDto.
     */
    @Transactional(noRollbackFor=com.sep490.bms.exception.LoginAttemptException.class)
    public LoginResponse login(LoginRequest request) {
        String identifier = request.getEmail().trim();
        Account account = accountRepository.findByEmailOrUsernameForUpdate(identifier)
                .orElseThrow(() -> missingLoginAccount(identifier));

        if (!passwordEncoder.matches(request.getPassword(), account.getPasswordHash())) {
            if(account.getStatus()==AccountStatus.ACTIVE) {
                account.setFailedLoginCount(account.getFailedLoginCount()+1);
                if(account.getFailedLoginCount()>=5) {
                    account.setStatus(AccountStatus.LOCKED);account.setLockedUntil(LocalDateTime.now().plusMinutes(10));account.revokeTokens();
                }
                accountRepository.save(account);
            }
            throw new com.sep490.bms.exception.LoginAttemptException();
        }

        if (account.getStatus() == AccountStatus.LOCKED) {
            throw new AppException("Tài khoản đã bị tạm khóa. Vui lòng liên hệ quản trị viên (MSG11)", HttpStatus.FORBIDDEN);
        }

        if (account.getStatus() == AccountStatus.DISABLED) {
            throw new AppException("Tài khoản đã bị vô hiệu hóa (MSG11)", HttpStatus.FORBIDDEN);
        }

        if (account.getRole() == Role.STAFF && (account.getLocationId() == null
                || locationRepository.findById(account.getLocationId()).filter(l -> "ACTIVE".equals(l.getStatus())).isEmpty())) {
            throw new AppException("Địa điểm của nhân viên đã bị khóa", HttpStatus.FORBIDDEN);
        }
        String token = jwtTokenProvider.generateToken(account);
        account.setFailedLoginCount(0);account.setLockedUntil(null);account.setLastLoginAt(LocalDateTime.now());
        audit.record(account.getId(), account.getRole(), account, AccountAuditAction.LOGIN, null, null);

        return LoginResponse.builder()
                .token(token)
                .tokenType("Bearer")
                .user(UserDto.fromEntity(account))
                .build();
    }

    private AppException missingLoginAccount(String identifier) {
        if (identifier.contains("@") && otpRequestRepository
                .findTopByEmailAndPurposeAndUsedAtIsNullOrderByCreatedAtDesc(identifier.toLowerCase(java.util.Locale.ROOT), OtpPurpose.REGISTER)
                .filter(pending -> pending.getPendingData() != null && pending.getExpiresAt().isAfter(LocalDateTime.now()))
                .isPresent()) {
            return new AppException("Email chưa được xác thực (MSG95)", HttpStatus.FORBIDDEN);
        }
        return new AppException("Tài khoản hoặc mật khẩu không chính xác (MSG10)", HttpStatus.UNAUTHORIZED);
    }

    /**
     * Logout ở BE tăng tokenVersion, làm mọi JWT thuộc thế hệ cũ mất hiệu lực ở request tiếp theo.
     * Khóa Account rồi so version tránh logout cũ đang chờ làm vô hiệu một thế hệ đăng nhập mới.
     * FE chỉ xóa storage sau khi xử lý response; xóa token ở trình duyệt không thay được bước thu hồi này.
     */
    @Transactional
    public void logout(UserPrincipal user) {
        if (user == null) throw new AppException("Yêu cầu đăng nhập", HttpStatus.UNAUTHORIZED);
        Account account = accountRepository.findByIdForUpdate(user.getId())
                .orElseThrow(() -> new AppException("Phiên đăng nhập không hợp lệ", HttpStatus.UNAUTHORIZED));
        // A queued logout with a stale token must not revoke a newly created generation.
        if (account.getTokenVersion() != user.getTokenVersion()) {
            throw new AppException("Phiên đăng nhập đã bị thu hồi", HttpStatus.UNAUTHORIZED);
        }
        account.revokeTokens();
        account.setUpdatedAt(LocalDateTime.now());
        accountRepository.save(account);
        audit.record(account.getId(), account.getRole(), account, AccountAuditAction.LOGOUT_ALL, null, null);
    }

    // Không có tài khoản hợp lệ thì không gửi thư. Phương thức không trả cờ tồn tại tài khoản cho FE.
    // Staff được Owner cấp lại mật khẩu qua StaffService, không đi qua email OTP của Player/Owner.
    @Transactional
    public void forgotPassword(ForgotPasswordRequest request) {
        String email = request.getEmail().trim().toLowerCase();
        otpLock.acquire(email);

        accountRepository.findByEmail(email).ifPresent(account -> {
            if (account.getStatus() == AccountStatus.ACTIVE && account.getRole() != Role.STAFF) {
                    checkOtpLimit(email);
                String otpCode = generateOtpCode();
                String codeHash = passwordEncoder.encode(otpCode);

                OtpRequest otpRequest = OtpRequest.builder()
                        .email(email)
                        .purpose(OtpPurpose.RESET_PASSWORD)
                        .codeHash(codeHash)
                        .failedAttempts(0)
                        .expiresAt(LocalDateTime.now().plusMinutes(OTP_EXPIRY_MINUTES))
                        .build();

                otpRequestRepository.invalidateUnused(email, OtpPurpose.RESET_PASSWORD, LocalDateTime.now());
                otpRequestRepository.save(otpRequest);
                emailService.sendPasswordResetOtp(email, otpCode);
            }
        });
    }

    // Đặt lại mật khẩu phải kiểm OTP RESET_PASSWORD, dùng mã một lần, khóa Account và revoke JWT cũ.
    // Nhánh OTP sai giữ failedAttempts giống verifyEmail; không dùng OTP đăng ký để reset mật khẩu.
    @Transactional(noRollbackFor = InvalidOtpException.class)
    public void resetPassword(ResetPasswordRequest request) {
        String email = request.getEmail().trim().toLowerCase();
        otpLock.acquire(email);
        String otp = request.getOtp().trim();

        OtpRequest otpRequest = otpRequestRepository
                .findTopByEmailAndPurposeAndUsedAtIsNullOrderByCreatedAtDesc(email, OtpPurpose.RESET_PASSWORD)
                .orElseThrow(() -> new AppException("Mã xác minh đã hết hạn. Vui lòng gửi mã mới. (MSG96)"));

        if (!otpRequest.getExpiresAt().isAfter(LocalDateTime.now())) {
            throw new AppException("Mã xác minh đã hết hạn. Vui lòng gửi mã mới. (MSG96)");
        }

        if (otpRequest.getFailedAttempts() >= MAX_FAILED_ATTEMPTS) {
            throw new AppException("Mã xác minh đã hết hạn. Vui lòng gửi mã mới. (MSG96)");
        }

        if (!passwordEncoder.matches(otp, otpRequest.getCodeHash())) {
            int attempts = otpRequest.getFailedAttempts() + 1;
            otpRequest.setFailedAttempts(attempts);
            otpRequestRepository.save(otpRequest);
            String message = attempts >= MAX_FAILED_ATTEMPTS
                    ? "Mã xác minh đã hết hạn. Vui lòng gửi mã mới. (MSG96)"
                    : incorrectOtp(attempts);
            throw new InvalidOtpException(message);
        }

        otpRequest.setUsedAt(LocalDateTime.now());
        otpRequestRepository.save(otpRequest);

        Account account = accountRepository.findByEmailForUpdate(email)
                .orElseThrow(() -> new AppException("Không tìm thấy tài khoản để đặt lại mật khẩu"));

        if (account.getRole() == Role.STAFF) throw new AppException("Nhân viên cần liên hệ Owner để cấp lại mật khẩu");
        if (account.getStatus() != AccountStatus.ACTIVE) {
            throw new AppException("Tài khoản không hoạt động", HttpStatus.FORBIDDEN);
        }
        otpRequestRepository.invalidateUnused(email, OtpPurpose.RESET_PASSWORD, LocalDateTime.now());
        account.setPasswordHash(passwordEncoder.encode(request.getNewPassword()));
        account.revokeTokens();
        account.setUpdatedAt(LocalDateTime.now());
        accountRepository.save(account);
        audit.record(account.getId(), account.getRole(), account, AccountAuditAction.PASSWORD_RESET, null, null);
    }

    private String generateOtpCode() {
        int code = 100000 + secureRandom.nextInt(900000);
        return String.valueOf(code);
    }

    private String incorrectOtp(int attempts) {
        return "Mã xác minh không đúng. Bạn còn " + (MAX_FAILED_ATTEMPTS - attempts) + " lần nhập. (MSG95)";
    }

    // Lấy tối đa 10 lần gửi gần nhất trong ngày, chọn mốc được gửi lại muộn nhất của ba giới hạn:
    // cách lần gần nhất 60 giây, không quá 5 lần/giờ, không quá 10 lần/ngày; vi phạm trả HTTP 429.
    private void checkOtpLimit(String email) {
        LocalDateTime now = LocalDateTime.now();
        var recent = otpRequestRepository.findRecentSendTimes(email, now.minusDays(1), PageRequest.of(0, 10));
        if (recent.isEmpty()) return;
        LocalDateTime retryAt = recent.get(0).plusSeconds(60);
        if (recent.size() >= 5) {
            LocalDateTime hourlyRetry = recent.get(4).plusHours(1);
            if (hourlyRetry.isAfter(retryAt)) retryAt = hourlyRetry;
        }
        if (recent.size() >= 10) {
            LocalDateTime dailyRetry = recent.get(9).plusDays(1);
            if (dailyRetry.isAfter(retryAt)) retryAt = dailyRetry;
        }
        if (retryAt.isAfter(now)) {
            long minutes = Math.max(1, (long) Math.ceil(Duration.between(now, retryAt).toMillis() / 60_000.0));
            throw new AppException("Bạn đã gửi mã quá số lần cho phép. Vui lòng thử lại sau "
                    + minutes + " phút. (MSG107)", HttpStatus.TOO_MANY_REQUESTS);
        }
    }
}
