package com.example.clouddbbe.module.auth.service;

import com.example.clouddbbe.core.exception.BusinessException;
import com.example.clouddbbe.core.security.CookieUtil;
import com.example.clouddbbe.core.security.JwtService;
import com.example.clouddbbe.module.activity.entity.ActionType;
import com.example.clouddbbe.module.activity.service.ActivityLogService;
import com.example.clouddbbe.module.auth.dto.AuthRequest;
import com.example.clouddbbe.module.auth.dto.AuthResponse;
import com.example.clouddbbe.module.auth.dto.ForgotPasswordRequest;
import com.example.clouddbbe.module.auth.dto.ResetPasswordRequest;
import com.example.clouddbbe.module.auth.dto.VerifyOtpRequest;
import com.example.clouddbbe.module.user.entity.Status;
import com.example.clouddbbe.module.user.entity.User;
import com.example.clouddbbe.module.user.repository.UserRepository;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

@Service
public class AuthServiceImpl implements AuthService {

    private final UserRepository userRepository;
    private final JwtService jwtService;
    private final CookieUtil cookieUtil;
    private final PasswordEncoder passwordEncoder;
    private final ActivityLogService activityLogService;
    private final PasswordResetOtpStore otpStore;
    private final ForgotPasswordMailService forgotPasswordMailService;

    public AuthServiceImpl(UserRepository userRepository,
                           JwtService jwtService,
                           CookieUtil cookieUtil,
                           PasswordEncoder passwordEncoder,
                           ActivityLogService activityLogService,
                           PasswordResetOtpStore otpStore,
                           ForgotPasswordMailService forgotPasswordMailService) {
        this.userRepository = userRepository;
        this.jwtService = jwtService;
        this.cookieUtil = cookieUtil;
        this.passwordEncoder = passwordEncoder;
        this.activityLogService = activityLogService;
        this.otpStore = otpStore;
        this.forgotPasswordMailService = forgotPasswordMailService;
    }

    @Override
    public void logout(HttpServletResponse response) {
        cookieUtil.deleteTokenCookie(response);
    }

    @Override
    public AuthResponse login(AuthRequest request, HttpServletResponse response) {
        User user = userRepository.findByUserAndEmail(request.usernameOrEmail())
                .orElseThrow(() -> new RuntimeException("Sai tài khoản hoặc mật khẩu"));

        if (!passwordEncoder.matches(request.password(), user.getPassword())) {
            throw new RuntimeException("Sai tài khoản hoặc mật khẩu");
        }

        if (user.getStatus() == Status.BANNED) {
            throw new RuntimeException("Tài khoản của bạn đã bị khóa!");
        }

        String token = jwtService.generateToken(user.getUsername(), user.getTokenVersion());
        cookieUtil.addTokenCookie(response, token);

        activityLogService.logTargetUser(
                user.getId(),
                user.getId(),
                ActionType.LOGIN,
                user.getUsername() + " đã đăng nhập lúc " + LocalDateTime.now()
        );
        return new AuthResponse(user.getUsername(), user.getRole(), user.getAvatar());
    }

    @Override
    public void sendForgotPasswordOtp(ForgotPasswordRequest request) {
        String email = request.email().trim().toLowerCase();
        otpStore.checkResendCooldown(email);

        User user = userRepository.findByEmail(email).orElse(null);
        // Trả về im lặng nếu email không tồn tại để tránh lộ danh sách tài khoản
        if (user == null) {
            return;
        }
        if (user.getStatus() == Status.BANNED) {
            throw new BusinessException(
                    "Tài khoản của bạn đang bị khóa, không thể đặt lại mật khẩu",
                    HttpStatus.FORBIDDEN
            );
        }

        String otp = otpStore.generateAndSave(email);
        String displayName = (user.getFullname() != null && !user.getFullname().isBlank())
                ? user.getFullname()
                : user.getUsername();

        forgotPasswordMailService.sendOtpEmail(
                user.getEmail(),
                displayName,
                otp,
                otpStore.getExpirationMinutes()
        );
    }

    @Override
    public void verifyForgotPasswordOtp(VerifyOtpRequest request) {
        otpStore.verify(request.email(), request.otp());
    }

    @Override
    @Transactional
    public void resetPasswordWithOtp(ResetPasswordRequest request) {
        String email = request.email().trim().toLowerCase();
        otpStore.verifyAndConsume(email, request.otp());

        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> new BusinessException(
                        "Không tìm thấy tài khoản với email này",
                        HttpStatus.NOT_FOUND
                ));

        if (user.getStatus() == Status.BANNED) {
            throw new BusinessException(
                    "Tài khoản của bạn đang bị khóa",
                    HttpStatus.FORBIDDEN
            );
        }

        user.setPassword(passwordEncoder.encode(request.newPassword()));
        // Tăng tokenVersion để đăng xuất toàn bộ phiên JWT cũ
        user.setTokenVersion(user.getTokenVersion() + 1);
        user.setUpdatedAt(LocalDateTime.now());
        userRepository.save(user);

        activityLogService.logTargetUser(
                user.getId(),
                user.getId(),
                ActionType.CHANGE_PASSWORD,
                user.getUsername() + " đã đặt lại mật khẩu qua OTP email"
        );
    }
}
