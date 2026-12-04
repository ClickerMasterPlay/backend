package com.resourcemagnate.app.auth;

import com.resourcemagnate.app.common.exception.BusinessException;
import com.resourcemagnate.app.config.AuthProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

/**
 * Opaque refresh tokens stored only as SHA-256 hashes.
 *
 * <p>Rotation: every refresh marks the presented token as rotated and issues a
 * new one in the same family. Presenting an already-rotated (or revoked) token
 * is treated as theft: the whole family is revoked and the request is rejected.
 */
@Service
@RequiredArgsConstructor
public class RefreshTokenService {

    public static final String INVALID_REFRESH_TOKEN = "INVALID_REFRESH_TOKEN";
    public static final String REFRESH_TOKEN_EXPIRED = "REFRESH_TOKEN_EXPIRED";
    public static final String REFRESH_TOKEN_REUSED = "REFRESH_TOKEN_REUSED";

    private static final int TOKEN_BYTES = 32;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final RefreshTokenRepository repository;
    private final AuthProperties properties;
    private final Clock clock;
    private final PlatformTransactionManager transactionManager;

    public record IssuedToken(String rawToken, UUID userId, UUID familyId, Instant expiresAt) {}

    public record Rotation(UUID userId, IssuedToken next) {}

    /** Issues a brand-new session. Its first token is the permanent family root. */
    public IssuedToken issue(UUID userId) {
        UUID family = UUID.randomUUID();
        return new TransactionTemplate(transactionManager).execute(
                status -> issueRow(userId, family, family, clock.instant()));
    }

    /**
     * Rotates the presented token. Throws:
     * <ul>
     *   <li>{@code INVALID_REFRESH_TOKEN} — unknown token;</li>
     *   <li>{@code REFRESH_TOKEN_EXPIRED} — past {@code expiresAt};</li>
     *   <li>{@code REFRESH_TOKEN_REUSED} — already rotated or revoked
     *       (theft signal, the whole family is revoked before throwing).</li>
     * </ul>
     */
    public Rotation rotate(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            throw new BusinessException(INVALID_REFRESH_TOKEN, "Refresh token is required");
        }

        RefreshToken existing = repository.findByTokenHash(sha256(rawToken))
                .orElseThrow(() -> new BusinessException(
                        INVALID_REFRESH_TOKEN, "Invalid refresh token"));

        // All operations on a session chain lock its permanent root row first.
        // This also serializes a replay of an ancestor with a successor's rotation.
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        RotationResult result = transaction.execute(status -> {
            RefreshToken root = repository.lockFamily(existing.getFamilyId()).orElse(null);
            if (root == null) {
                return new RotationResult(null, INVALID_REFRESH_TOKEN);
            }
            RefreshToken current = repository.findById(existing.getId()).orElseThrow();
            Instant now = clock.instant();
            if (root.isRevoked() || current.isRevoked() || current.isRotated()) {
                repository.revokeFamily(current.getFamilyId(), now);
                return new RotationResult(null, REFRESH_TOKEN_REUSED);
            }
            if (current.isExpired(now)) {
                return new RotationResult(null, REFRESH_TOKEN_EXPIRED);
            }
            repository.markRotated(current.getId(), now);
            IssuedToken next = issueRow(current.getUserId(), current.getFamilyId(),
                    UUID.randomUUID(), now);
            return new RotationResult(new Rotation(current.getUserId(), next), null);
        });

        // Throw only AFTER commit, otherwise the family revocation would roll back.
        if (result.error() != null) {
            throw new BusinessException(result.error(), "Refresh token is no longer valid");
        }
        return result.rotation();
    }

    private record RotationResult(Rotation rotation, String error) {}

    /** Revokes the session family (logout). Idempotent: unknown tokens are ignored. */
    public void revoke(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return;
        }
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            repository.findByTokenHash(sha256(rawToken)).ifPresent(token -> {
                repository.lockFamily(token.getFamilyId());
                // Revoke the session chain, including a successor created by rotation.
                repository.revokeFamily(token.getFamilyId(), clock.instant());
            });
        });
    }

    /** Revokes every active token of a user (password change, admin action). */
    public void revokeAllForUser(UUID userId) {
        new TransactionTemplate(transactionManager).executeWithoutResult(
                status -> repository.revokeAllForUser(userId, clock.instant()));
    }

    /** Daily cleanup of tokens that expired more than a week ago. */
    @Scheduled(cron = "0 0 5 * * *")
    public void deleteExpiredTokens() {
        new TransactionTemplate(transactionManager).executeWithoutResult(
                status -> repository.deleteExpiredBefore(
                        clock.instant().minus(Duration.ofDays(7))));
    }

    private IssuedToken issueRow(UUID userId, UUID familyId, UUID tokenId, Instant now) {
        byte[] bytes = new byte[TOKEN_BYTES];
        RANDOM.nextBytes(bytes);
        String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);

        RefreshToken token = RefreshToken.builder()
                .id(tokenId)
                .userId(userId)
                .tokenHash(sha256(raw))
                .familyId(familyId)
                .expiresAt(now.plus(properties.refreshTokenTtl()))
                .build();
        repository.save(token);

        return new IssuedToken(raw, userId, familyId, token.getExpiresAt());
    }

    static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }
}
