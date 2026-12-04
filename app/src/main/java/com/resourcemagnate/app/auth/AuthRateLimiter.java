package com.resourcemagnate.app.auth;

import com.resourcemagnate.app.common.exception.BusinessException;
import com.resourcemagnate.app.config.AuthProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Fixed-window rate limit for login/refresh attempts, backed by Redis
 * (INCR + EXPIRE). Falls back to a local in-memory window when Redis is
 * unavailable so the endpoint stays protected either way.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class AuthRateLimiter {

    private static final String KEY_PREFIX = "auth_rl:";
    private static final DefaultRedisScript<Long> INCREMENT = new DefaultRedisScript<>("""
            local count = redis.call('INCR', KEYS[1])
            if count == 1 then redis.call('PEXPIRE', KEYS[1], ARGV[1]) end
            return count
            """, Long.class);
    private static final long WARN_INTERVAL_NANOS = Duration.ofMinutes(1).toNanos();

    private final StringRedisTemplate redisTemplate;
    private final AuthProperties properties;

    private final ConcurrentHashMap<String, LocalWindow> localWindows = new ConcurrentHashMap<>();
    private final AtomicLong lastWarningAt = new AtomicLong(Long.MIN_VALUE);

    /** Increments the attempt counter and throws RATE_LIMIT_EXCEEDED when over the limit. */
    public void check(String key) {
        String redisKey = KEY_PREFIX + RefreshTokenService.sha256(key);
        long count;
        try {
            Long value = redisTemplate.execute(INCREMENT, List.of(redisKey),
                    Long.toString(properties.loginRateWindow().toMillis()));
            count = value != null ? value : localIncrement(key);
        } catch (DataAccessException ex) {
            warnRedisUnavailable(ex);
            count = localIncrement(key);
        }

        if (count > properties.loginRateLimitMax()) {
            throw new BusinessException(
                    "RATE_LIMIT_EXCEEDED",
                    "Too many attempts; please wait and try again");
        }
    }

    /** Clears the counter after a successful login so honest users are not punished. */
    public void reset(String key) {
        try {
            redisTemplate.delete(KEY_PREFIX + RefreshTokenService.sha256(key));
        } catch (DataAccessException ex) {
            warnRedisUnavailable(ex);
        }
        localWindows.remove(key);
    }

    private long localIncrement(String key) {
        long now = System.nanoTime();
        long windowNanos = properties.loginRateWindow().toNanos();
        LocalWindow window = localWindows.compute(key, (k, existing) -> {
            if (existing == null || now >= existing.windowEndNanos) {
                return new LocalWindow(now + windowNanos, 1L);
            }
            return new LocalWindow(existing.windowEndNanos, existing.count + 1);
        });
        if (localWindows.size() > 10_000) {
            localWindows.entrySet().removeIf(e -> now >= e.getValue().windowEndNanos);
        }
        return window.count;
    }

    private void warnRedisUnavailable(DataAccessException ex) {
        long now = System.nanoTime();
        long previous = lastWarningAt.get();
        if ((previous == Long.MIN_VALUE || now - previous >= WARN_INTERVAL_NANOS)
                && lastWarningAt.compareAndSet(previous, now)) {
            log.warn("Redis rate limiter unavailable; using local fallback", ex);
        }
    }

    private record LocalWindow(long windowEndNanos, long count) {}
}
