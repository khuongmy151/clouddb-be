package com.example.clouddbbe.module.auth.service;

import com.example.clouddbbe.module.auth.dto.AuthRequest;
import com.example.clouddbbe.module.auth.dto.AuthResponse;
import com.example.clouddbbe.module.auth.dto.ForgotPasswordRequest;
import com.example.clouddbbe.module.auth.dto.ResetPasswordRequest;
import com.example.clouddbbe.module.auth.dto.VerifyOtpRequest;
import jakarta.servlet.http.HttpServletResponse;

public interface AuthService {
    AuthResponse login(AuthRequest authRequest, HttpServletResponse response);

    void logout(HttpServletResponse response);

    void sendForgotPasswordOtp(ForgotPasswordRequest request);

    void verifyForgotPasswordOtp(VerifyOtpRequest request);

    void resetPasswordWithOtp(ResetPasswordRequest request);
}
