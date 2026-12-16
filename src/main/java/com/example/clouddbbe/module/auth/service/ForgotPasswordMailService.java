package com.example.clouddbbe.module.auth.service;

import jakarta.mail.internet.MimeMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.thymeleaf.TemplateEngine;
import org.thymeleaf.context.Context;

import java.nio.charset.StandardCharsets;

@Slf4j
@Service
@RequiredArgsConstructor
public class ForgotPasswordMailService {

    private final JavaMailSender mailSender;
    private final TemplateEngine templateEngine;

    @Value("${spring.mail.username:}")
    private String fromEmail;

    @Async
    public void sendOtpEmail(String toEmail, String displayName, String otpCode, int expirationMinutes) {
        try {
            Context context = new Context();
            context.setVariable("displayName", displayName);
            context.setVariable("otpCode", otpCode);
            context.setVariable("expirationMinutes", expirationMinutes);

            String htmlContent = templateEngine.process("forgot-password-otp", context);

            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(
                    message,
                    MimeMessageHelper.MULTIPART_MODE_MIXED_RELATED,
                    StandardCharsets.UTF_8.name()
            );

            if (fromEmail != null && !fromEmail.isBlank()) {
                helper.setFrom(fromEmail);
            }
            helper.setTo(toEmail);
            helper.setSubject("[CloudDB] Mã OTP đặt lại mật khẩu");
            helper.setText(htmlContent, true);

            mailSender.send(message);
            log.info("Đã gửi email OTP đặt lại mật khẩu tới {}", toEmail);
        } catch (Exception e) {
            log.error("Không thể gửi email OTP tới {}: {}", toEmail, e.getMessage());
        }
    }
}
