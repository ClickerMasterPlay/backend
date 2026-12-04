package com.resourcemagnate.app.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Authentication settings.
 *
 * @param jwtSecret          base64-encoded HS256 signing key (>= 32 bytes decoded)
 * @param accessTokenTtl     access JWT lifetime
 * @param refreshTokenTtl    opaque refresh token lifetime
 * @param legacyXUserId      temporary bridge: accept the old X-User-Id header
 *                           when no Authorization: Bearer header is present
 * @param loginRateLimitMax  failed login/refresh attempts per window before 429
 * @param loginRateWindow    rate-limit window length
 */
@ConfigurationProperties("app.auth")
public record AuthProperties(
        String jwtSecret,
        Duration accessTokenTtl,
        Duration refreshTokenTtl,
        boolean legacyXUserId,
        int loginRateLimitMax,
        Duration loginRateWindow
) {
    public AuthProperties {
        if (accessTokenTtl == null) accessTokenTtl = Duration.ofMinutes(15);
        if (refreshTokenTtl == null) refreshTokenTtl = Duration.ofDays(30);
        if (loginRateWindow == null) loginRateWindow = Duration.ofMinutes(5);
        if (loginRateLimitMax <= 0) loginRateLimitMax = 10;
        if (accessTokenTtl.toSeconds() <= 0 || refreshTokenTtl.isNegative()
                || refreshTokenTtl.isZero() || loginRateWindow.toMillis() <= 0) {
            throw new IllegalArgumentException("Authentication durations must be positive");
        }
    }
}
