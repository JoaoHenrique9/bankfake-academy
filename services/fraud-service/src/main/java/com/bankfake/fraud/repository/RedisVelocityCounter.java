package com.bankfake.fraud.repository;

import java.time.Duration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

@Component
public class RedisVelocityCounter implements VelocityCounter {

    public static final Duration WINDOW = Duration.ofSeconds(60);

    private final StringRedisTemplate redis;

    public RedisVelocityCounter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public long increment(String accountId) {
        String key = "fraud:velocity:" + accountId;
        Long count = redis.opsForValue().increment(key);
        if (count != null && count == 1L) {
            redis.expire(key, WINDOW);
        }
        return count == null ? 0L : count;
    }
}
