package com.resourcemagnate.app.auth;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Lock;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface RefreshTokenRepository extends JpaRepository<RefreshToken, UUID> {

    Optional<RefreshToken> findByTokenHash(String tokenHash);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM RefreshToken t WHERE t.id = :familyId")
    Optional<RefreshToken> lockFamily(@Param("familyId") UUID familyId);

    /**
     * Marks a token as rotated while the caller holds its family root lock.
     */
    @Modifying
    @Query("""
            UPDATE RefreshToken t
               SET t.rotatedAt = :now
             WHERE t.id = :id
               AND t.rotatedAt IS NULL
               AND t.revokedAt IS NULL
            """)
    int markRotated(@Param("id") UUID id, @Param("now") Instant now);

    @Modifying
    @Query("""
            UPDATE RefreshToken t
               SET t.revokedAt = :now
             WHERE t.familyId = :familyId
               AND t.revokedAt IS NULL
            """)
    int revokeFamily(@Param("familyId") UUID familyId, @Param("now") Instant now);

    @Modifying
    @Query("""
            UPDATE RefreshToken t
               SET t.revokedAt = :now
             WHERE t.userId = :userId
               AND t.revokedAt IS NULL
            """)
    int revokeAllForUser(@Param("userId") UUID userId, @Param("now") Instant now);

    @Modifying
    @Query("""
            DELETE FROM RefreshToken t
             WHERE t.familyId NOT IN (
                 SELECT active.familyId FROM RefreshToken active
                  WHERE active.expiresAt >= :cutoff
             )
            """)
    int deleteExpiredBefore(@Param("cutoff") Instant cutoff);
}
