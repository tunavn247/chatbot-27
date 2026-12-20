package com.tuna.chatbot.platform.shared.ratelimit;

import com.tuna.chatbot.platform.shared.config.AppProperties;
import com.tuna.chatbot.platform.shared.error.GlobalExceptionHandler;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Set;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/**
 * CF-40. Đặt trong chuỗi Spring Security SAU xác thực Bearer để giới hạn chat theo người dùng.
 *
 * <ul>
 *   <li>{@code POST /api/v1/auth/login|register}: theo IP client (chống dò mật khẩu / spam đăng ký). IP lấy từ
 *       {@code X-Forwarded-For} do Caddy ghi đè — platform-api không được mở cổng trực tiếp ra Internet.
 *       {@code refresh}/{@code logout} KHÔNG giới hạn: cần refresh token 256-bit (không dò được), và chặn nhầm sẽ
 *       đăng xuất cả văn phòng dùng chung một IP NAT.
 *   <li>{@code POST /api/v1/chat/**}: theo user id (JWT {@code sub}) — bảo vệ chi phí LLM.
 * </ul>
 *
 * Không áp cho async dispatch của SSE ({@link OncePerRequestFilter} mặc định bỏ qua).
 */
public class RateLimitFilter extends OncePerRequestFilter {

    private static final Set<String> AUTH_PATHS = Set.of(
            "/api/v1/auth/login",
            "/api/v1/auth/register",
            "/api/v1/auth/change-password",
            "/api/v1/auth/password/forgot",
            "/api/v1/auth/password/reset");
    private static final String CHAT_PREFIX = "/api/v1/chat/";
    /** CF-60: chat qua khoá API — cùng ngưỡng với chat, đếm theo khoá. */
    private static final String PUBLIC_CHAT = "/api/public/v1/chat";

    private final RedisRateLimiter limiter;
    private final AppProperties.RateLimit config;
    private final JsonMapper jsonMapper;

    public RateLimitFilter(RedisRateLimiter limiter, AppProperties.RateLimit config, JsonMapper jsonMapper) {
        this.limiter = limiter;
        this.config = config;
        this.jsonMapper = jsonMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!config.enabled() || !HttpMethod.POST.matches(request.getMethod())) {
            return true;
        }
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return !(AUTH_PATHS.contains(path) || path.startsWith(CHAT_PREFIX) || path.equals(PUBLIC_CHAT));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        boolean auth = AUTH_PATHS.contains(path);
        AppProperties.RateLimit.Rule rule = auth ? config.auth() : config.chat();
        String key = auth ? "auth:ip:" + request.getRemoteAddr() : "chat:" + principalKey(request);

        RedisRateLimiter.Decision decision = limiter.acquire(key, rule.limit(), rule.window());
        response.setHeader("RateLimit-Limit", Integer.toString(decision.limit()));
        response.setHeader("RateLimit-Remaining", Integer.toString(decision.remaining()));
        if (decision.allowed()) {
            chain.doFilter(request, response);
            return;
        }
        long retryAfterSeconds = Math.max(1, (decision.retryAfter().toMillis() + 999) / 1000);
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader("Retry-After", Long.toString(retryAfterSeconds));
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        String detail = auth
                ? "Quá nhiều yêu cầu đăng nhập/đăng ký/mật khẩu. Thử lại sau " + retryAfterSeconds + " giây."
                : "Bạn gửi câu hỏi quá nhanh. Thử lại sau " + retryAfterSeconds + " giây.";
        var problem = GlobalExceptionHandler.problem(HttpStatus.TOO_MANY_REQUESTS, "rate_limited", detail);
        problem.setProperty("retryAfterSeconds", retryAfterSeconds);
        response.getWriter().write(jsonMapper.writeValueAsString(problem));
    }

    private static String principalKey(HttpServletRequest request) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null
                && authentication.isAuthenticated()
                && !(authentication instanceof AnonymousAuthenticationToken)) {
            return "user:" + authentication.getName();
        }
        return "ip:" + request.getRemoteAddr(); // chưa xác thực — Security sẽ trả 401 sau đó
    }
}
