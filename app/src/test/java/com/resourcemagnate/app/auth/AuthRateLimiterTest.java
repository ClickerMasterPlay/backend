package com.resourcemagnate.app.auth;

import com.resourcemagnate.app.common.exception.BusinessException;
import com.resourcemagnate.app.config.AuthProperties;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AuthRateLimiterTest {
    @Test
    void redisLimitRejectsEleventhAttempt() {
        var redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class)))
                .thenReturn(10L, 11L);
        var limiter = new AuthRateLimiter(redis, properties());
        assertDoesNotThrow(() -> limiter.check("login:test"));
        assertEquals("RATE_LIMIT_EXCEEDED",
                assertThrows(BusinessException.class, () -> limiter.check("login:test")).getErrorCode());
    }

    @Test
    void unavailableRedisStillLimitsLocallyAndResetClearsWindow() {
        var redis = mock(StringRedisTemplate.class);
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class)))
                .thenThrow(new DataAccessResourceFailureException("offline"));
        var limiter = new AuthRateLimiter(redis, properties());
        for (int i = 0; i < 10; i++) limiter.check("login:test");
        assertThrows(BusinessException.class, () -> limiter.check("login:test"));
        assertDoesNotThrow(() -> limiter.check("login:other"));
        limiter.reset("login:test");
        assertDoesNotThrow(() -> limiter.check("login:test"));
    }

    private AuthProperties properties() {
        return new AuthProperties(null, null, null, false, 10, null);
    }
}
