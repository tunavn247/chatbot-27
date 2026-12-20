package com.tuna.chatbot.platform.shared.ratelimit;

import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * Fixed-window counter trong Redis (một script Lua nguyên tử: INCR + PEXPIRE lần đầu). Dùng chung cho mọi instance
 * platform-api. Redis lỗi ⇒ cho qua (fail-open): rate limit là lớp bảo vệ phụ, không được làm sập đăng nhập/chat.
 */
@Component
public class RedisRateLimiter {

    /** Kết quả một lần xin quota. {@code retryAfter} chỉ có nghĩa khi {@code allowed == false}. */
    public record Decision(boolean allowed, int limit, int remaining, Duration retryAfter) {

        static Decision unlimited(int limit) {
            return new Decision(true, limit, limit, Duration.ZERO);
        }
    }

    private static final Logger log = LoggerFactory.getLogger(RedisRateLimiter.class);
    private static final String KEY_PREFIX = "rl:";

    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> SCRIPT = RedisScript.of("""
            local current = redis.call('INCR', KEYS[1])
            local ttl = redis.call('PTTL', KEYS[1])
            if current == 1 or ttl < 0 then
              redis.call('PEXPIRE', KEYS[1], ARGV[1])
              ttl = tonumber(ARGV[1])
            end
            return {current, ttl}
            """, List.class);

    private final StringRedisTemplate redis;

    public RedisRateLimiter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public Decision acquire(String key, int limit, Duration window) {
        try {
            List<?> reply = redis.execute(SCRIPT, List.of(KEY_PREFIX + key), Long.toString(window.toMillis()));
            if (reply == null || reply.size() < 2) {
                return Decision.unlimited(limit);
            }
            long count = ((Number) reply.get(0)).longValue();
            long ttlMillis = Math.max(0, ((Number) reply.get(1)).longValue());
            int remaining = (int) Math.max(0, limit - count);
            return new Decision(count <= limit, limit, remaining, Duration.ofMillis(ttlMillis));
        } catch (RuntimeException e) {
            log.warn("Rate limiter không truy cập được Redis — cho qua: {}", e.toString());
            return Decision.unlimited(limit);
        }
    }
}
