package com.resourcemagnate.app;

import com.resourcemagnate.app.auth.AuthRateLimiter;
import com.resourcemagnate.app.auth.AuthService;
import com.resourcemagnate.app.auth.JwtService;
import com.resourcemagnate.app.auth.RefreshTokenService;
import com.resourcemagnate.app.auth.dto.AuthResponse;
import com.resourcemagnate.app.economy.MachineCollectionService;
import com.resourcemagnate.app.economy.dto.BalanceResponse;
import com.resourcemagnate.app.economy.dto.MachineCollectionResponse;
import com.resourcemagnate.app.progress.PlayerProgress;
import com.resourcemagnate.app.progress.PlayerProgressRepository;
import com.resourcemagnate.app.user.User;
import com.resourcemagnate.app.user.UserRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AuthOfflineRewardTest {

    @Mock private UserRepository userRepository;
    @Mock private PlayerProgressRepository progressRepository;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private MachineCollectionService machineCollectionService;
    @Mock private JwtService jwtService;
    @Mock private RefreshTokenService refreshTokenService;
    @Mock private AuthRateLimiter authRateLimiter;

    @Test
    void login_shouldCollectOfflineProductionAndReturnIt() {
        Instant now = Instant.parse("2026-11-08T10:00:00Z");
        UUID userId = UUID.randomUUID();
        User user = new User();
        user.setId(userId);
        user.setGuest(false);
        user.setEmail("player@example.com");
        user.setPasswordHash("hash");

        PlayerProgress progress = new PlayerProgress();
        progress.setUserId(userId);
        progress.setCredits(500L);
        progress.setClickPower(1.5);
        progress.setResources(Map.of("stone", 240L));

        when(userRepository.findByEmail("player@example.com"))
                .thenReturn(Optional.of(user));
        when(passwordEncoder.matches("password", "hash")).thenReturn(true);
        when(progressRepository.findByUserId(userId))
                .thenReturn(Optional.of(progress));
        when(machineCollectionService.collect(userId)).thenReturn(
                new MachineCollectionResponse(
                        Map.of("stone", 240L),
                        120L,
                        new BalanceResponse(500L, Map.of("stone", 240L)),
                        now
                )
        );
        when(jwtService.createAccessToken(userId, false)).thenReturn("access-token");
        when(jwtService.accessTokenTtlSeconds()).thenReturn(900L);
        when(refreshTokenService.issue(userId)).thenReturn(
                new RefreshTokenService.IssuedToken(
                        "refresh-token", userId, UUID.randomUUID(), now.plusSeconds(3600))
        );

        AuthService authService = new AuthService(
                userRepository,
                progressRepository,
                passwordEncoder,
                machineCollectionService,
                Clock.fixed(now, ZoneOffset.UTC),
                jwtService,
                refreshTokenService,
                authRateLimiter
        );

        AuthResponse response = authService.login(
                "player@example.com", "password"
        );

        assertEquals(Map.of("stone", 240L), response.getOfflineRewards());
        assertEquals(120L, response.getOfflineCredits());
        assertEquals(now, user.getLastLoginAt());
        assertEquals(now, progress.getLastSeenAt());
        assertEquals("access-token", response.getAccessToken());
        assertEquals("refresh-token", response.getRefreshToken());
        assertEquals("Bearer", response.getTokenType());
        assertEquals(900L, response.getExpiresIn());
    }
}
