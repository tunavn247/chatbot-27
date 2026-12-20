package com.tuna.chatbot.platform.shared.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.function.BiConsumer;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * CF-60: xác thực {@code Authorization: Bearer tcb_…} cho chain {@code /api/public/**}. Thiếu header ⇒ đi tiếp (entry
 * point trả 401); có header mà khoá không hợp lệ ⇒ 401 {@code invalid_api_key} ngay. Không bao giờ log khoá.
 */
public class ApiKeyAuthenticationFilter extends OncePerRequestFilter {

    static final String ROLE = "API_KEY";
    private static final String BEARER = "Bearer ";

    private final ApiKeyAuthenticator authenticator;
    private final BiConsumer<HttpServletResponse, String> reject;

    public ApiKeyAuthenticationFilter(
            ApiKeyAuthenticator authenticator, BiConsumer<HttpServletResponse, String> reject) {
        this.authenticator = authenticator;
        this.reject = reject;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String header = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || header.isBlank()) {
            chain.doFilter(request, response);
            return;
        }
        String raw = header.regionMatches(true, 0, BEARER, 0, BEARER.length())
                ? header.substring(BEARER.length()).strip()
                : "";
        var principal = authenticator.authenticate(raw);
        if (principal.isEmpty()) {
            reject.accept(response, "Khoá API không hợp lệ hoặc đã bị thu hồi");
            return;
        }
        var authentication = UsernamePasswordAuthenticationToken.authenticated(
                principal.get(), null, List.of(new SimpleGrantedAuthority("ROLE_" + ROLE)));
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        try {
            chain.doFilter(request, response);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }
}
