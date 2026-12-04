package com.resourcemagnate.app.leaderboard;

import com.resourcemagnate.app.common.exception.BusinessException;
import com.resourcemagnate.app.progress.PlayerProgress;
import com.resourcemagnate.app.progress.PlayerProgressRepository;
import com.resourcemagnate.app.user.User;
import com.resourcemagnate.app.user.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Write side of the leaderboard.
 *
 * <p>All writes run with {@link Propagation#REQUIRES_NEW} on purpose: read
 * paths (for example {@code FriendService.getFriendLeaderboard}) may execute
 * inside read-only transactions, and a write joining such a transaction is
 * silently discarded by Hibernate or rejected by PostgreSQL. An independent
 * transaction makes the score update commit no matter what the caller's
 * transaction looks like. This also removes the self-invocation problem:
 * callers always reach these methods through the Spring proxy.</p>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class LeaderboardScoreWriter {

    private final StringRedisTemplate redisTemplate;
    private final UserRepository userRepository;
    private final PlayerProgressRepository progressRepository;
    private final CurrentLeaderboardRepository currentLeaderboardRepository;
    private final ScoreCalculator scoreCalculator;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void updatePlayerScore(UUID userId) {
        PlayerProgress progress = progressRepository.findByUserId(userId)
                .orElseThrow(() -> new BusinessException(
                        "PROGRESS_NOT_FOUND", "Player progress not found"
                ));

        ScoreCalculator.ScoreBreakdown breakdown = scoreCalculator.calculate(
                progress, progress.getEquippedToolCode()
        );

        redisTemplate.opsForZSet().add(
                LeaderboardService.REDIS_KEY, userId.toString(), breakdown.score()
        );

        CurrentLeaderboard current = currentLeaderboardRepository.findByUserId(userId)
                .orElse(new CurrentLeaderboard());

        current.setUserId(userId);
        current.setScore(breakdown.score());
        current.setCredits(breakdown.credits());
        current.setTotalResourcesValue(breakdown.totalResourcesValue());
        current.setClickPower(breakdown.clickPower());
        current.setUpdatedAt(Instant.now());
        currentLeaderboardRepository.save(current);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void refreshFullLeaderboard() {
        log.info("Starting full leaderboard refresh");

        List<UUID> allUserIds = userRepository.findAll().stream()
                .map(User::getId)
                .toList();

        if (allUserIds.isEmpty()) {
            return;
        }

        Map<UUID, PlayerProgress> progressMap = progressRepository
                .findAllById(allUserIds)
                .stream().collect(Collectors.toMap(PlayerProgress::getUserId, p -> p));

        List<ScoredUser> scoredUsers = new ArrayList<>();
        for (Map.Entry<UUID, PlayerProgress> entry : progressMap.entrySet()) {
            ScoreCalculator.ScoreBreakdown breakdown = scoreCalculator.calculate(
                    entry.getValue(), entry.getValue().getEquippedToolCode()
            );
            scoredUsers.add(new ScoredUser(entry.getKey(), breakdown.score(), breakdown));
        }

        if (scoredUsers.isEmpty()) {
            return;
        }
        scoredUsers.sort((a, b) -> Long.compare(b.score(), a.score()));

        // Build the new ranking under a staging key and swap it in atomically
        // after the database transaction commits: readers never observe a
        // partial or wiped leaderboard, and a rollback leaves the previous
        // data intact.
        String stagingKey = LeaderboardService.REDIS_KEY + ":staging";
        redisTemplate.delete(stagingKey);

        Set<ZSetOperations.TypedTuple<String>> tuples = new HashSet<>();
        List<CurrentLeaderboard> rows = new ArrayList<>(scoredUsers.size());
        for (int i = 0; i < scoredUsers.size(); i++) {
            ScoredUser su = scoredUsers.get(i);
            tuples.add(ZSetOperations.TypedTuple.of(
                    su.userId().toString(), (double) su.score()
            ));

            CurrentLeaderboard cl = new CurrentLeaderboard();
            cl.setUserId(su.userId());
            cl.setScore(su.score());
            cl.setRank(i + 1);
            cl.setCredits(su.breakdown().credits());
            cl.setTotalResourcesValue(su.breakdown().totalResourcesValue());
            cl.setClickPower(su.breakdown().clickPower());
            cl.setUpdatedAt(Instant.now());
            rows.add(cl);
        }

        redisTemplate.opsForZSet().add(stagingKey, tuples);
        currentLeaderboardRepository.saveAll(rows);

        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            publishStagedLeaderboard(stagingKey);
                        }
                    }
            );
        } else {
            publishStagedLeaderboard(stagingKey);
        }

        log.info("Leaderboard refreshed for {} players", scoredUsers.size());
    }

    private void publishStagedLeaderboard(String stagingKey) {
        try {
            // RENAME replaces the destination atomically, so readers see
            // either the complete old or the complete new ranking.
            redisTemplate.rename(stagingKey, LeaderboardService.REDIS_KEY);
        } catch (Exception ex) {
            log.warn("Failed to publish staged leaderboard to Redis", ex);
        }
    }

    private record ScoredUser(
            UUID userId,
            long score,
            ScoreCalculator.ScoreBreakdown breakdown
    ) {}
}
