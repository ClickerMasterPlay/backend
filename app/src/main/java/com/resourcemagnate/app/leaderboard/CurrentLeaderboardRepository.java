package com.resourcemagnate.app.leaderboard;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.math.BigDecimal;

@Repository
public interface CurrentLeaderboardRepository extends JpaRepository<CurrentLeaderboard, UUID> {
    
    Optional<CurrentLeaderboard> findByUserId(UUID userId);

    /**
     * A read-then-save (or merge) can queue an INSERT before another refresh
     * creates the same PK. Resolve that race atomically in PostgreSQL.
     * A single-player refresh does not recalculate ranks: null preserves one
     * assigned by the full refresh.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            INSERT INTO current_leaderboard
                (user_id, score, rank, credits, diamonds, click_power, updated_at)
            VALUES (:userId, :score, :rank, :credits, :diamonds, :clickPower, CURRENT_TIMESTAMP)
            ON CONFLICT (user_id) DO UPDATE SET
                score = EXCLUDED.score,
                rank = COALESCE(EXCLUDED.rank, current_leaderboard.rank),
                credits = EXCLUDED.credits,
                diamonds = EXCLUDED.diamonds,
                click_power = EXCLUDED.click_power,
                updated_at = EXCLUDED.updated_at
            """, nativeQuery = true)
    int upsert(@Param("userId") UUID userId,
               @Param("score") long score,
               @Param("rank") Integer rank,
               @Param("credits") BigDecimal credits,
               @Param("diamonds") long diamonds,
               @Param("clickPower") double clickPower);
    
    @Query("SELECT cl FROM CurrentLeaderboard cl ORDER BY cl.rank ASC")
    List<CurrentLeaderboard> findTopByOrderByRankAsc(int limit);
    
    @Query("SELECT COUNT(*) FROM CurrentLeaderboard")
    long countAll();
}
