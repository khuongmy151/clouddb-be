package com.example.clouddbbe.module.auth.service;

import com.example.clouddbbe.core.exception.BusinessException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class PasswordResetOtpStore {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    @Value("${app.auth.otp.expiration-minutes:5}")
    private int expirationMinutes;

    @Value("${app.auth.otp.resend-cooldown-seconds:60}")
    private long resendCooldownSeconds;

    @Value("${app.auth.otp.max-attempts:5}")
    private int maxAttempts;

    private final Map<String, OtpEntry> store = new ConcurrentHashMap<>();

    private static class OtpEntry {
        final String otpHash;
        final Instant expiresAt;
        final Instant lastSentAt;
        int failedAttempts;

        OtpEntry(String otpHash, Instant expiresAt, Instant lastSentAt) {
            this.otpHash = otpHash;
            this.expiresAt = expiresAt;
            this.lastSentAt = lastSentAt;
            this.failedAttempts = 0;
        }
    }

    public int getExpirationMinutes() {
        return expirationMinutes;
    }

    public void checkResendCooldown(String email) {
        String key = normalizeEmail(email);
        OtpEntry existing = store.get(key);
        if (existing == null) return;

        Instant now = Instant.now();
        Instant nextAllowedAt = existing.lastSentAt.plusSeconds(resendCooldownSeconds);
        if (now.isBefore(nextAllowedAt)) {
            long waitSeconds = Math.max(1, Duration.between(now, nextAllowedAt).getSeconds());
            throw new BusinessException(
                    "Vui lòng đợi " + waitSeconds + " giây trước khi yêu cầu mã OTP mới",
                    HttpStatus.TOO_MANY_REQUESTS
            );
        }
    }

    public String generateAndSave(String email) {
        String key = normalizeEmail(email);
        String otp = String.format("%06d", SECURE_RANDOM.nextInt(1_000_000));
        Instant now = Instant.now();
        store.put(key, new OtpEntry(
                sha256(otp),
                now.plusSeconds(expirationMinutes * 60L),
                now
        ));
        return otp;
    }

    public void verify(String email, String otp) {
        validateInternal(email, otp, false);
    }

    public void verifyAndConsume(String email, String otp) {
        validateInternal(email, otp, true);
    }

    private void validateInternal(String email, String otp, boolean consumeOnSuccess) {
        String key = normalizeEmail(email);
        OtpEntry entry = store.get(key);

        if (entry == null) {
            throw new BusinessException(
                    "Mã OTP không tồn tại hoặc đã hết hạn. Vui lòng yêu cầu mã mới.",
                    HttpStatus.BAD_REQUEST
            );
        }

        synchronized (entry) {
            if (Instant.now().isAfter(entry.expiresAt)) {
                store.remove(key, entry);
                throw new BusinessException(
                        "Mã OTP đã hết hạn. Vui lòng yêu cầu mã mới.",
                        HttpStatus.BAD_REQUEST
                );
            }

            if (!MessageDigest.isEqual(
                    entry.otpHash.getBytes(StandardCharsets.UTF_8),
                    sha256(otp).getBytes(StandardCharsets.UTF_8)
            )) {
                entry.failedAttempts++;
                if (entry.failedAttempts >= maxAttempts) {
                    store.remove(key, entry);
                    throw new BusinessException(
                            "Bạn đã nhập sai OTP quá " + maxAttempts + " lần. Vui lòng yêu cầu mã mới.",
                            HttpStatus.BAD_REQUEST
                    );
                }
                int remaining = maxAttempts - entry.failedAttempts;
                throw new BusinessException(
                        "Mã OTP không chính xác. Còn lại " + remaining + " lần thử.",
                        HttpStatus.BAD_REQUEST
                );
            }

            if (consumeOnSuccess) {
                store.remove(key, entry);
            }
        }
    }

    @Scheduled(fixedRateString = "${app.auth.otp.cleanup-interval-ms:300000}")
    public void cleanupExpired() {
        Instant now = Instant.now();
        store.entrySet().removeIf(e -> now.isAfter(e.getValue().expiresAt));
    }

    private String normalizeEmail(String email) {
        return email.trim().toLowerCase();
    }

    private String sha256(String raw) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(raw.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 không khả dụng", e);
        }
    }
}
