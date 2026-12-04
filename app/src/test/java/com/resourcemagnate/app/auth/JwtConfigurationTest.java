package com.resourcemagnate.app.auth;

import com.resourcemagnate.app.config.AuthProperties;
import com.resourcemagnate.app.config.JwtConfig;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.JwtException;

import java.time.Clock;
import java.util.Base64;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class JwtConfigurationTest {
    private final JwtConfig config = new JwtConfig();

    @Test
    void signsAndValidatesMinimalClaims() {
        var properties = properties(Base64.getEncoder().encodeToString(new byte[32]));
        var service = new JwtService(config.jwtEncoder(properties), config.jwtDecoder(properties),
                properties, Clock.systemUTC());
        UUID userId = UUID.randomUUID();
        var jwt = service.decode(service.createAccessToken(userId, true));
        assertEquals(userId.toString(), jwt.getSubject());
        assertEquals(Boolean.TRUE, jwt.getClaim("guest"));
        assertEquals(900, java.time.Duration.between(jwt.getIssuedAt(), jwt.getExpiresAt()).toSeconds());
        assertNull(jwt.getClaim("email"));
        assertNull(jwt.getClaim("password"));
    }

    @Test
    void differentSigningKeyIsRejected() {
        var original = properties(Base64.getEncoder().encodeToString(new byte[32]));
        byte[] otherKey = new byte[32];
        java.util.Arrays.fill(otherKey, (byte) 42);
        var other = properties(Base64.getEncoder().encodeToString(otherKey));
        var service = new JwtService(config.jwtEncoder(original), config.jwtDecoder(original),
                original, Clock.systemUTC());
        String token = service.createAccessToken(UUID.randomUUID(), false);
        assertThrows(JwtException.class, () -> config.jwtDecoder(other).decode(token));
    }

    @Test
    void missingWeakOrMalformedSigningKeyFailsStartup() {
        assertThrows(IllegalStateException.class, () -> config.jwtDecoder(properties("")));
        assertThrows(IllegalStateException.class, () -> config.jwtDecoder(properties("not-base64!")));
        assertThrows(IllegalStateException.class, () -> config.jwtEncoder(
                properties(Base64.getEncoder().encodeToString(new byte[16]))));
    }

    private AuthProperties properties(String secret) {
        return new AuthProperties(secret, null, null, false, 10, null);
    }
}
