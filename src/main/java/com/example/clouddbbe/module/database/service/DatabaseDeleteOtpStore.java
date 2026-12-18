package com.example.clouddbbe.module.database.service;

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
public class DatabaseDeleteOtpStore {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    @Value("${app.database.delete-otp.expiration-minutes:5}")
    private int expirationMinutes;

    @Value("${app.database.delete-otp.resend-cooldown-seconds:60}")
    private long resendCooldownSeconds;

    @Value("${app.database.delete-otp.max-attempts:5}")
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
        }
    }

    public int getExpirationMinutes() {
        return expirationMinutes;
    }

    public long getResendCooldownSeconds() {
        return resendCooldownSeconds;
    }

    public void checkResendCooldown(Integer userId, Integer databaseId) {
        String key = buildKey(userId, databaseId);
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

    public String generateAndSave(Integer userId, Integer databaseId) {
        String key = buildKey(userId, databaseId);
        String otp = String.format("%06d", SECURE_RANDOM.nextInt(1_000_000));
        Instant now = Instant.now();
        store.put(key, new OtpEntry(
                sha256(otp),
                now.plusSeconds(expirationMinutes * 60L),
                now
        ));
        return otp;
    }

    public void verifyAndConsume(Integer userId, Integer databaseId, String otp) {
        if (otp == null || otp.isBlank()) {
            throw new BusinessException("Vui lòng nhập mã OTP xác nhận xóa database", HttpStatus.BAD_REQUEST);
        }

        String key = buildKey(userId, databaseId);
        OtpEntry entry = store.get(key);
        if (entry == null) {
            throw new BusinessException(
                    "Mã OTP không tồn tại hoặc đã hết hạn. Vui lòng gửi lại mã mới.",
                    HttpStatus.BAD_REQUEST
            );
        }

        synchronized (entry) {
            if (Instant.now().isAfter(entry.expiresAt)) {
                store.remove(key, entry);
                throw new BusinessException(
                        "Mã OTP đã hết hạn. Vui lòng gửi lại mã mới.",
                        HttpStatus.BAD_REQUEST
                );
            }

            byte[] expected = entry.otpHash.getBytes(StandardCharsets.UTF_8);
            byte[] actual = sha256(otp.trim()).getBytes(StandardCharsets.UTF_8);

            if (!MessageDigest.isEqual(expected, actual)) {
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

            store.remove(key, entry);
        }
    }

    @Scheduled(fixedRateString = "${app.database.delete-otp.cleanup-interval-ms:300000}")
    public void cleanupExpired() {
        Instant now = Instant.now();
        store.entrySet().removeIf(e -> now.isAfter(e.getValue().expiresAt));
    }

    private String buildKey(Integer userId, Integer databaseId) {
        return userId + ":" + databaseId;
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
