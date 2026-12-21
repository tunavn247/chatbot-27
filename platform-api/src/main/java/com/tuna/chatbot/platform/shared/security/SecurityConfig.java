package com.tuna.chatbot.platform.shared.security;

import com.tuna.chatbot.platform.shared.config.AppProperties;
import com.tuna.chatbot.platform.shared.error.GlobalExceptionHandler;
import com.tuna.chatbot.platform.shared.ratelimit.RateLimitFilter;
import com.tuna.chatbot.platform.shared.ratelimit.RedisRateLimiter;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import tools.jackson.databind.json.JsonMapper;

@Configuration
public class SecurityConfig {

    /**
     * CF-61: API widget công khai {@code /api/public/v1/widgets/**}. Khoá công khai, origin và CORS đã được bộ lọc của
     * module {@code widget} kiểm trước Spring Security; token khách kiểm trong controller. Chain này chỉ tắt JWT, CSRF,
     * session và CORS mặc định cho đường dẫn đó (đứng trước chain khoá API).
     */
    @Bean
    @Order(0)
    SecurityFilterChain widgetFilterChain(HttpSecurity http) throws Exception {
        http.securityMatcher("/api/public/v1/widgets/**")
                .csrf(AbstractHttpConfigurer::disable)
                .cors(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll());
        return http.build();
    }

    /**
     * CF-60: {@code /api/public/**} — chỉ khoá API ({@code Bearer tcb_…}), không JWT, không CORS (khoá bí mật chỉ dùng
     * phía server), không session. Chain này đứng trước chain chính.
     */
    @Bean
    @Order(1)
    SecurityFilterChain publicApiFilterChain(
            HttpSecurity http,
            JsonMapper jsonMapper,
            RedisRateLimiter rateLimiter,
            AppProperties properties,
            ApiKeyAuthenticator apiKeys)
            throws Exception {
        var apiKeyFilter = new ApiKeyAuthenticationFilter(apiKeys, (response, detail) -> {
            try {
                writeProblem(response, jsonMapper, HttpStatus.UNAUTHORIZED, "invalid_api_key", detail);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });
        http.securityMatcher("/api/public/**")
                .addFilterBefore(apiKeyFilter, AnonymousAuthenticationFilter.class)
                .addFilterAfter(
                        new RateLimitFilter(rateLimiter, properties.rateLimit(), jsonMapper),
                        ApiKeyAuthenticationFilter.class)
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(auth -> auth.dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR)
                        .permitAll()
                        .anyRequest()
                        .hasRole(ApiKeyAuthenticationFilter.ROLE))
                .exceptionHandling(e -> e.authenticationEntryPoint((request, response, ex) -> writeProblem(
                                response,
                                jsonMapper,
                                HttpStatus.UNAUTHORIZED,
                                "invalid_api_key",
                                "Cần khoá API (Authorization: Bearer tcb_…)"))
                        .accessDeniedHandler((request, response, ex) -> writeProblem(
                                response,
                                jsonMapper,
                                HttpStatus.FORBIDDEN,
                                "forbidden",
                                "Bạn không có quyền thực hiện thao tác này")));
        return http.build();
    }

    @Bean
    SecurityFilterChain securityFilterChain(
            HttpSecurity http, JsonMapper jsonMapper, RedisRateLimiter rateLimiter, AppProperties properties)
            throws Exception {
        // Không khai báo filter này là @Bean — Boot sẽ đăng ký thêm nó như servlet filter (chạy 2 lần, trước xác thực).
        http.addFilterAfter(
                new RateLimitFilter(rateLimiter, properties.rateLimit(), jsonMapper),
                BearerTokenAuthenticationFilter.class);
        http.csrf(AbstractHttpConfigurer::disable) // API Bearer; refresh cookie SameSite=Strict + Path hẹp
                .cors(Customizer.withDefaults())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        // SseEmitter hoàn tất bằng async dispatch — không chặn lại lần nữa.
                        .dispatcherTypeMatchers(DispatcherType.ASYNC, DispatcherType.ERROR)
                        .permitAll()
                        .requestMatchers("/api/v1/auth/**", "/actuator/health/**", "/actuator/info")
                        .permitAll()
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html")
                        .permitAll()
                        .requestMatchers("/internal/**")
                        .permitAll() // đã qua ServiceTokenFilter
                        .requestMatchers(HttpMethod.OPTIONS, "/**")
                        .permitAll()
                        // CF-02 — MEMBER chỉ chat: hồ sơ, trợ lý (chỉ đọc), hội thoại/tin nhắn của chính mình.
                        .requestMatchers(
                                HttpMethod.GET,
                                "/api/v1/me",
                                "/api/v1/workspaces",
                                "/api/v1/assistants",
                                "/api/v1/assistants/*")
                        .authenticated()
                        .requestMatchers(
                                "/api/v1/chat/**",
                                "/api/v1/conversations/**",
                                "/api/v1/messages/**",
                                "/api/v1/invitations/**")
                        .authenticated()
                        // Mọi API còn lại (kể cả endpoint thêm sau này) chỉ dành cho quản trị.
                        .requestMatchers("/api/**")
                        .hasAnyRole(Roles.OWNER, Roles.ADMIN)
                        .anyRequest()
                        .authenticated())
                .exceptionHandling(e -> e.accessDeniedHandler((request, response, ex) -> writeProblem(
                        response,
                        jsonMapper,
                        HttpStatus.FORBIDDEN,
                        "forbidden",
                        "Bạn không có quyền thực hiện thao tác này")))
                .oauth2ResourceServer(o -> o.jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter()))
                        .authenticationEntryPoint((request, response, ex) -> writeProblem(
                                response, jsonMapper, HttpStatus.UNAUTHORIZED, "unauthorized", "Cần đăng nhập")));
        return http.build();
    }

    private static void writeProblem(
            HttpServletResponse response, JsonMapper jsonMapper, HttpStatus status, String code, String detail)
            throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(jsonMapper.writeValueAsString(GlobalExceptionHandler.problem(status, code, detail)));
    }

    private static JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(Roles.authorities());
        return converter;
    }

    @Bean
    ServiceTokenFilter serviceTokenFilter(AppProperties properties) {
        return new ServiceTokenFilter(properties);
    }

    /** CF-44: khoá RS256 (đang ký + khoá cũ còn xác minh). */
    @Bean
    JwtKeys jwtKeys(AppProperties properties) {
        return JwtKeys.from(properties.jwt());
    }

    @Bean
    JwtEncoder jwtEncoder(JwtKeys keys) {
        return keys.encoder();
    }

    @Bean
    JwtDecoder jwtDecoder(JwtKeys keys) {
        return keys.decoder();
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);
    }

    @Bean
    CorsConfigurationSource corsConfigurationSource(AppProperties properties) {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(properties.corsOrigins());
        config.addAllowedMethod("*");
        config.addAllowedHeader("*");
        config.setAllowCredentials(true);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", config);
        return source;
    }
}
