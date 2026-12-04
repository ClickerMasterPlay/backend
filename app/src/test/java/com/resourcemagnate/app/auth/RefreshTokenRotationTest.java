package com.resourcemagnate.app.auth;

import com.resourcemagnate.app.common.exception.BusinessException;
import com.resourcemagnate.app.config.AuthProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import com.resourcemagnate.app.user.UserRepository;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Refresh token rotation: issue → rotate → old token reuse revokes the family.
 */
@SpringBootTest
class RefreshTokenRotationTest {

    @Autowired private RefreshTokenService refreshTokenService;
    @Autowired private RefreshTokenRepository refreshTokenRepository;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private AuthService authService;
    @Autowired private UserRepository userRepository;
    @Autowired private AuthRateLimiter rateLimiter;
    @Autowired private org.springframework.data.redis.core.StringRedisTemplate redis;

    private UUID userId;

    @BeforeEach
    void createUser() {
        userId = authService.createGuest().getUserId();
    }

    private final List<UUID> families = new java.util.ArrayList<>();

    @AfterEach
    void cleanup() {
        for (UUID familyId : families) {
            refreshTokenRepository.findAll().stream()
                    .filter(t -> t.getFamilyId().equals(familyId))
                    .forEach(refreshTokenRepository::delete);
        }
        families.clear();
        userRepository.deleteById(userId);
    }

    @Test
    void rotate_issuesNewTokenAndMarksOldOneRotated() {
        RefreshTokenService.IssuedToken first = refreshTokenService.issue(userId);
        families.add(first.familyId());

        RefreshTokenService.Rotation rotation = refreshTokenService.rotate(first.rawToken());

        assertEquals(userId, rotation.userId());
        assertNotEquals(first.rawToken(), rotation.next().rawToken());
        assertEquals(first.familyId(), rotation.next().familyId());

        RefreshToken stored = refreshTokenRepository.findByTokenHash(
                RefreshTokenService.sha256(first.rawToken())).orElseThrow();
        assertNotNull(stored.getRotatedAt(), "old token must be marked rotated");
        assertNull(stored.getRevokedAt());
    }

    @Test
    void rotate_reusingRotatedToken_revokesWholeFamily() {
        RefreshTokenService.IssuedToken first = refreshTokenService.issue(userId);
        families.add(first.familyId());

        RefreshTokenService.Rotation rotation = refreshTokenService.rotate(first.rawToken());
        String secondRaw = rotation.next().rawToken();

        // Attacker replays the stolen, already-rotated token.
        BusinessException ex = assertThrows(BusinessException.class,
                () -> refreshTokenService.rotate(first.rawToken()));
        assertEquals(RefreshTokenService.REFRESH_TOKEN_REUSED, ex.getErrorCode());

        // The legitimate successor must be dead too.
        BusinessException successor = assertThrows(BusinessException.class,
                () -> refreshTokenService.rotate(secondRaw));
        assertEquals(RefreshTokenService.REFRESH_TOKEN_REUSED, successor.getErrorCode());

        long revoked = refreshTokenRepository.findAll().stream()
                .filter(t -> t.getFamilyId().equals(first.familyId()))
                .filter(RefreshToken::isRevoked)
                .count();
        assertEquals(2, revoked, "both tokens of the family must be revoked");
    }

    @Test
    void rotate_unknownToken_isRejected() {
        BusinessException ex = assertThrows(BusinessException.class,
                () -> refreshTokenService.rotate("no-such-token"));
        assertEquals(RefreshTokenService.INVALID_REFRESH_TOKEN, ex.getErrorCode());
    }

    @Test
    void rotate_expiredToken_isRejected() {
        RefreshTokenService.IssuedToken first = refreshTokenService.issue(userId);
        families.add(first.familyId());

        // Rebuild the service with a clock past the token's expiry.
        AuthProperties shortLived = new AuthProperties(
                "secret", Duration.ofMinutes(15), Duration.ofMillis(1),
                true, 10, Duration.ofMinutes(5));
        RefreshTokenService expiredAware = new RefreshTokenService(
                refreshTokenRepository, shortLived,
                Clock.fixed(refreshTokenRepository.findByTokenHash(
                        RefreshTokenService.sha256(first.rawToken())).orElseThrow().getExpiresAt(),
                        ZoneOffset.UTC),
                transactionManager);

        BusinessException ex = assertThrows(BusinessException.class,
                () -> expiredAware.rotate(first.rawToken()));
        assertEquals(RefreshTokenService.REFRESH_TOKEN_EXPIRED, ex.getErrorCode());
    }

    @Test
    void revoke_makesTokenUnusable() {
        RefreshTokenService.IssuedToken first = refreshTokenService.issue(userId);
        families.add(first.familyId());

        refreshTokenService.revoke(first.rawToken());

        BusinessException ex = assertThrows(BusinessException.class,
                () -> refreshTokenService.rotate(first.rawToken()));
        assertEquals(RefreshTokenService.REFRESH_TOKEN_REUSED, ex.getErrorCode());
    }

    @Test
    void revoke_unknownToken_isIdempotent() {
        assertDoesNotThrow(() -> refreshTokenService.revoke("no-such-token"));
        assertDoesNotThrow(() -> refreshTokenService.revoke(null));
        assertDoesNotThrow(() -> refreshTokenService.revoke("  "));
    }

    @Test
    void concurrentRotationAllowsOnlyOneSuccessAndRevokesItsSuccessor() throws Exception {
        var first = refreshTokenService.issue(userId);
        families.add(first.familyId());
        var start = new java.util.concurrent.CountDownLatch(1);
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<Object> task = () -> {
                start.await();
                try {
                    return refreshTokenService.rotate(first.rawToken());
                } catch (BusinessException ex) {
                    return ex.getErrorCode();
                }
            };
            var one = executor.submit(task);
            var two = executor.submit(task);
            start.countDown();
            Object a = one.get(10, java.util.concurrent.TimeUnit.SECONDS);
            Object b = two.get(10, java.util.concurrent.TimeUnit.SECONDS);
            var winner = a instanceof RefreshTokenService.Rotation rotation
                    ? rotation : (RefreshTokenService.Rotation) b;
            assertEquals(RefreshTokenService.REFRESH_TOKEN_REUSED,
                    a instanceof String ? a : b);
            assertThrows(BusinessException.class,
                    () -> refreshTokenService.rotate(winner.next().rawToken()));
        }
    }

    @Test
    void logoutWithAncestorRevokesCurrentSuccessor() {
        var first = refreshTokenService.issue(userId);
        families.add(first.familyId());
        var next = refreshTokenService.rotate(first.rawToken()).next();
        refreshTokenService.revoke(first.rawToken());
        assertThrows(BusinessException.class, () -> refreshTokenService.rotate(next.rawToken()));
    }

    @Test
    void redisRateWindowHasTtlAndRejectsEleventhAttempt() {
        String key = "test:" + UUID.randomUUID();
        try {
            for (int i = 0; i < 10; i++) rateLimiter.check(key);
            assertTrue(redis.getExpire("auth_rl:" + RefreshTokenService.sha256(key)) > 0);
            assertThrows(BusinessException.class, () -> rateLimiter.check(key));
        } finally {
            rateLimiter.reset(key);
        }
    }

    @Test
    void reuseRevocationSurvivesCallerTransactionRollback() {
        var first = refreshTokenService.issue(userId);
        families.add(first.familyId());
        var second = refreshTokenService.rotate(first.rawToken()).next();
        new org.springframework.transaction.support.TransactionTemplate(transactionManager)
                .executeWithoutResult(status -> {
                    assertThrows(BusinessException.class,
                            () -> refreshTokenService.rotate(first.rawToken()));
                    status.setRollbackOnly();
                });
        assertThrows(BusinessException.class, () -> refreshTokenService.rotate(second.rawToken()));
    }
}
