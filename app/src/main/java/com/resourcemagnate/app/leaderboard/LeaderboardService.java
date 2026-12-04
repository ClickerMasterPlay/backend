package com.resourcemagnate.app.leaderboard;

import com.resourcemagnate.app.leaderboard.dto.LeaderboardEntry;
import com.resourcemagnate.app.leaderboard.dto.LeaderboardResponse;
import com.resourcemagnate.app.progress.PlayerProgress;
import com.resourcemagnate.app.progress.PlayerProgressRepository;
import com.resourcemagnate.app.user.User;
import com.resourcemagnate.app.user.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Read side of the leaderboard. All writes (single-score updates and full
 * refreshes) are delegated to {@link LeaderboardScoreWriter}, which runs in
 * its own transaction so they are never swallowed by a read-only caller
 * transaction. This class intentionally holds no write logic.
 */
@Service
@RequiredArgsConstructor
public class LeaderboardService {

    public static final String REDIS_KEY = "leaderboard:scores";
    private static final int DEFAULT_TOP_LIMIT = 100;

    private final StringRedisTemplate redisTemplate;
    private final UserRepository userRepository;
    private final PlayerProgressRepository progressRepository;
    private final ScoreCalculator scoreCalculator;
    private final LeaderboardScoreWriter scoreWriter;

    public LeaderboardResponse getLeaderboard(UUID userId, int topLimit) {
        if (topLimit <= 0 || topLimit > 1000) {
            topLimit = DEFAULT_TOP_LIMIT;
        }

        // Refresh the requesting player's score before reading so the
        // ranking is not stale. The write commits in its own transaction.
        scoreWriter.updatePlayerScore(userId);

        List<LeaderboardEntry> top = getTopFromRedis(topLimit);
        LeaderboardEntry me = getMyEntry(userId);
        long totalPlayers = getTotalPlayersFromRedis();

        return LeaderboardResponse.builder()
                .top(top)
                .me(me)
                .totalPlayers(totalPlayers)
                .build();
    }

    /**
     * Kept for API compatibility ({@code POST /leaderboard/refresh});
     * delegates to the transactional writer.
     */
    public void updatePlayerScore(UUID userId) {
        scoreWriter.updatePlayerScore(userId);
    }

    /**
     * Kept for the scheduled trigger; delegates to the transactional writer.
     */
    @Scheduled(fixedRate = 300000)
    public void refreshFullLeaderboard() {
        scoreWriter.refreshFullLeaderboard();
    }

    private List<LeaderboardEntry> getTopFromRedis(int limit) {
        Set<ZSetOperations.TypedTuple<String>> tuples = redisTemplate
                .opsForZSet()
                .reverseRangeWithScores(REDIS_KEY, 0, limit - 1);

        if (tuples == null || tuples.isEmpty()) {
            return refreshAndGetTop(limit);
        }

        List<String> userIds = tuples.stream()
                .map(ZSetOperations.TypedTuple::getValue)
                .toList();

        Map<UUID, User> users = userRepository.findAllById(
                userIds.stream().map(UUID::fromString).toList()
        ).stream().collect(Collectors.toMap(User::getId, u -> u));

        Map<UUID, PlayerProgress> progressMap = progressRepository
                .findAllById(userIds.stream().map(UUID::fromString).toList())
                .stream().collect(Collectors.toMap(PlayerProgress::getUserId, p -> p));

        List<LeaderboardEntry> result = new ArrayList<>();
        int rank = 1;
        for (ZSetOperations.TypedTuple<String> tuple : tuples) {
            UUID uid = UUID.fromString(tuple.getValue());
            User user = users.get(uid);
            PlayerProgress progress = progressMap.get(uid);

            if (user != null && progress != null) {
                ScoreCalculator.ScoreBreakdown breakdown = scoreCalculator.calculate(
                        progress, progress.getEquippedToolCode()
                );

                result.add(LeaderboardEntry.builder()
                        .rank(rank++)
                        .userId(uid)
                        .displayName(user.getDisplayName())
                        .score(breakdown.score())
                        .credits(breakdown.credits())
                        .totalResourcesValue(breakdown.totalResourcesValue())
                        .clickPower(breakdown.clickPower())
                        .build());
            }
        }
        return result;
    }

    private LeaderboardEntry getMyEntry(UUID userId) {
        Long rank = redisTemplate.opsForZSet().reverseRank(REDIS_KEY, userId.toString());
        Double score = redisTemplate.opsForZSet().score(REDIS_KEY, userId.toString());

        if (rank == null || score == null) {
            return null;
        }

        User user = userRepository.findById(userId).orElse(null);
        PlayerProgress progress = progressRepository.findByUserId(userId).orElse(null);

        if (user == null || progress == null) {
            return null;
        }

        ScoreCalculator.ScoreBreakdown breakdown = scoreCalculator.calculate(
                progress, progress.getEquippedToolCode()
        );

        return LeaderboardEntry.builder()
                .rank(rank.intValue() + 1)
                .userId(userId)
                .displayName(user.getDisplayName())
                .score(breakdown.score())
                .credits(breakdown.credits())
                .totalResourcesValue(breakdown.totalResourcesValue())
                .clickPower(breakdown.clickPower())
                .build();
    }

    private long getTotalPlayersFromRedis() {
        Long count = redisTemplate.opsForZSet().zCard(REDIS_KEY);
        return count != null ? count : 0;
    }

    private List<LeaderboardEntry> refreshAndGetTop(int limit) {
        if (!allPlayersInRedis()) {
            scoreWriter.refreshFullLeaderboard();
        }
        return getTopFromRedis(limit);
    }

    private boolean allPlayersInRedis() {
        Long count = redisTemplate.opsForZSet().zCard(REDIS_KEY);
        return count != null && count > 0;
    }
}
