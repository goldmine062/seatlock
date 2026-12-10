package com.seatlock.ratelimit;

import com.seatlock.common.ApiException;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

@Component
public class HoldRateLimiter {
    private static final RedisScript<Long> INCREMENT = RedisScript.of(
            new ClassPathResource("redis/hold-rate-limit.lua"), Long.class);

    private final StringRedisTemplate redis;
    private final String maxRequests;
    private final String windowSeconds;

    public HoldRateLimiter(StringRedisTemplate redis,
                           @Value("${seatlock.ratelimit.holds-per-window}") int maxRequests,
                           @Value("${seatlock.ratelimit.window-seconds}") int windowSeconds) {
        if (maxRequests < 1 || windowSeconds < 1) {
            throw new IllegalArgumentException("The hold rate limit and its window must be positive.");
        }
        this.redis = redis;
        this.maxRequests = Integer.toString(maxRequests);
        this.windowSeconds = Integer.toString(windowSeconds);
    }

    public void requirePermit(String userId) {
        Long retryAfterSeconds = redis.execute(INCREMENT, List.of("ratelimit:holds:" + userId),
                maxRequests, windowSeconds);
        if (retryAfterSeconds == null) {
            throw new IllegalStateException("Redis returned no hold rate-limit result.");
        }
        if (retryAfterSeconds > 0) {
            throw ApiException.rateLimitExceeded(retryAfterSeconds);
        }
    }
}
