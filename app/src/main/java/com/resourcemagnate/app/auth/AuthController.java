package com.resourcemagnate.app.auth;

import com.resourcemagnate.app.auth.dto.AuthResponse;
import com.resourcemagnate.app.auth.dto.LoginRequest;
import com.resourcemagnate.app.auth.dto.RefreshTokenRequest;
import com.resourcemagnate.app.auth.dto.RegisterRequest;
import jakarta.validation.Valid;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.http.CacheControl;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;
    private final AuthRateLimiter authRateLimiter;

    @PostMapping("/guest")
    @io.swagger.v3.oas.annotations.security.SecurityRequirements
    public ResponseEntity<AuthResponse> createGuest() {
        AuthResponse response = authService.createGuest();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
    }

    @PostMapping("/register")
    public ResponseEntity<AuthResponse> register(
            @CurrentUser UUID userId,
            @Valid @RequestBody RegisterRequest request) {

        AuthResponse response = authService.register(userId, request);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
    }

    @PostMapping("/login")
    @io.swagger.v3.oas.annotations.security.SecurityRequirements
    public ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest request,
                                             HttpServletRequest servletRequest) {
        authRateLimiter.check("login-ip:" + servletRequest.getRemoteAddr());
        AuthResponse response = authService.login(request.getEmail(), request.getPassword());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(response);
    }

    @PostMapping("/refresh")
    @io.swagger.v3.oas.annotations.security.SecurityRequirements
    public ResponseEntity<AuthResponse> refresh(
            @Valid @RequestBody RefreshTokenRequest request,
            HttpServletRequest servletRequest) {
        authRateLimiter.check("refresh-ip:" + servletRequest.getRemoteAddr());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(authService.refresh(request.getRefreshToken()));
    }

    @PostMapping("/logout")
    @io.swagger.v3.oas.annotations.security.SecurityRequirements
    public ResponseEntity<Map<String, String>> logout(
            @Valid @RequestBody RefreshTokenRequest request) {
        authService.logout(request.getRefreshToken());
        return ResponseEntity.ok(Map.of("status", "logged_out"));
    }
}
