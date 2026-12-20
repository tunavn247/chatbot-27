package com.tuna.chatbot.platform.shared.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tuna.chatbot.platform.shared.config.AppProperties;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.json.JsonMapper;

class RateLimitFilterTest {

    private final RedisRateLimiter limiter = mock(RedisRateLimiter.class);
    private final AppProperties.RateLimit config =
            new AppProperties.RateLimit(true, new AppProperties.RateLimit.Rule(5, Duration.ofMinutes(1)), null);
    private final RateLimitFilter filter =
            new RateLimitFilter(limiter, config, JsonMapper.builder().build());

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private static MockHttpServletRequest post(String uri) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", uri);
        request.setRemoteAddr("203.0.113.7");
        return request;
    }

    @Test
    void authRequestsAreLimitedPerClientIp() throws Exception {
        when(limiter.acquire("auth:ip:203.0.113.7", 5, Duration.ofMinutes(1)))
                .thenReturn(new RedisRateLimiter.Decision(true, 5, 4, Duration.ofSeconds(50)));
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(post("/api/v1/auth/login"), response, chain);

        assertThat(chain.getRequest()).isNotNull();
        assertThat(response.getHeader("RateLimit-Remaining")).isEqualTo("4");
    }

    @Test
    void exceededLimitReturns429ProblemWithRetryAfter() throws Exception {
        when(limiter.acquire(anyString(), eq(5), eq(Duration.ofMinutes(1))))
                .thenReturn(new RedisRateLimiter.Decision(false, 5, 0, Duration.ofMillis(41_200)));
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(post("/api/v1/auth/register"), response, chain);

        assertThat(chain.getRequest()).as("không đi tiếp").isNull();
        assertThat(response.getStatus()).isEqualTo(429);
        assertThat(response.getHeader("Retry-After")).isEqualTo("42");
        assertThat(response.getContentType()).startsWith("application/problem+json");
        assertThat(response.getContentAsString())
                .contains("\"code\":\"rate_limited\"")
                .contains("\"retryAfterSeconds\":42");
    }

    @Test
    void chatIsLimitedPerAuthenticatedUserWithDefaultRule() throws Exception {
        var auth = new TestingAuthenticationToken("user-123", null, "ROLE_USER");
        auth.setAuthenticated(true);
        SecurityContextHolder.getContext().setAuthentication(auth);
        when(limiter.acquire("chat:user:user-123", 20, Duration.ofMinutes(1)))
                .thenReturn(new RedisRateLimiter.Decision(true, 20, 19, Duration.ofSeconds(60)));

        filter.doFilter(post("/api/v1/chat/stream"), new MockHttpServletResponse(), new MockFilterChain());

        verify(limiter).acquire("chat:user:user-123", 20, Duration.ofMinutes(1));
    }

    @Test
    void otherRequestsAndDisabledConfigPassThrough() throws Exception {
        filter.doFilter(
                new MockHttpServletRequest("GET", "/api/v1/chat/stream"),
                new MockHttpServletResponse(),
                new MockFilterChain());
        filter.doFilter(post("/api/v1/knowledge-bases"), new MockHttpServletResponse(), new MockFilterChain());
        filter.doFilter(post("/api/v1/auth/refresh"), new MockHttpServletResponse(), new MockFilterChain());
        filter.doFilter(post("/api/v1/auth/logout"), new MockHttpServletResponse(), new MockFilterChain());
        var disabled = new RateLimitFilter(
                limiter,
                new AppProperties.RateLimit(false, null, null),
                JsonMapper.builder().build());
        disabled.doFilter(post("/api/v1/auth/login"), new MockHttpServletResponse(), new MockFilterChain());
        verifyNoInteractions(limiter);
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void limiterParsesScriptReplyAndFailsOpen() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        RedisRateLimiter real = new RedisRateLimiter(redis);
        when(redis.execute(org.mockito.ArgumentMatchers.<RedisScript<List>>any(), eq(List.of("rl:k")), eq("60000")))
                .thenReturn(List.of(6L, 30_000L))
                .thenThrow(new IllegalStateException("redis down"));

        var denied = real.acquire("k", 5, Duration.ofMinutes(1));
        assertThat(denied.allowed()).isFalse();
        assertThat(denied.remaining()).isZero();
        assertThat(denied.retryAfter()).isEqualTo(Duration.ofSeconds(30));

        assertThat(real.acquire("k", 5, Duration.ofMinutes(1)).allowed())
                .as("fail-open")
                .isTrue();
    }
}
