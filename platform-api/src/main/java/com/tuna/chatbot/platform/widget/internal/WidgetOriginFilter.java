package com.tuna.chatbot.platform.widget.internal;

import com.tuna.chatbot.platform.shared.error.GlobalExceptionHandler;
import com.tuna.chatbot.platform.widget.WidgetService;
import com.tuna.chatbot.platform.widget.WidgetService.ActiveWidget;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/**
 * CF-61: cổng của API widget công khai {@code /api/public/v1/widgets/{publicKey}/…}, chạy TRƯỚC Spring Security.
 *
 * <ul>
 *   <li>Khoá lạ / widget đã tắt ⇒ 404 {@code widget_not_found}.
 *   <li>{@code Origin} thiếu hoặc không thuộc danh sách của chính widget ⇒ 403 {@code origin_not_allowed}, không có
 *       header CORS (trình duyệt không đọc được phản hồi).
 *   <li>Origin hợp lệ ⇒ CORS cho đúng origin đó (không credentials); preflight trả 204 ngay.
 * </ul>
 *
 * Widget hợp lệ được gắn vào request ({@link #ATTRIBUTE}) cho controller.
 */
public class WidgetOriginFilter extends OncePerRequestFilter {

    public static final String PREFIX = "/api/public/v1/widgets/";
    public static final String ATTRIBUTE = "com.tuna.chatbot.platform.widget.ActiveWidget";

    private final WidgetService widgets;
    private final JsonMapper jsonMapper;

    public WidgetOriginFilter(WidgetService widgets, JsonMapper jsonMapper) {
        this.widgets = widgets;
        this.jsonMapper = jsonMapper;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !path(request).startsWith(PREFIX);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String rest = path(request).substring(PREFIX.length());
        int slash = rest.indexOf('/');
        String key = slash < 0 ? rest : rest.substring(0, slash);
        Optional<ActiveWidget> widget = widgets.active(key);
        if (widget.isEmpty()) {
            problem(response, HttpStatus.NOT_FOUND, "widget_not_found", "Widget không tồn tại hoặc đã tắt");
            return;
        }
        String origin = request.getHeader(HttpHeaders.ORIGIN);
        if (origin == null || !widget.get().allows(origin)) {
            problem(response, HttpStatus.FORBIDDEN, "origin_not_allowed", "Website này không được phép dùng widget");
            return;
        }
        response.setHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, origin);
        response.addHeader(HttpHeaders.VARY, HttpHeaders.ORIGIN);
        response.setHeader(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, "Retry-After");
        if (HttpMethod.OPTIONS.matches(request.getMethod())
                && request.getHeader(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD) != null) {
            response.setHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS, "GET, POST");
            response.setHeader(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS, "Authorization, Content-Type");
            response.setHeader(HttpHeaders.ACCESS_CONTROL_MAX_AGE, "600");
            response.setStatus(HttpStatus.NO_CONTENT.value());
            return;
        }
        request.setAttribute(ATTRIBUTE, widget.get());
        chain.doFilter(request, response);
    }

    private static String path(HttpServletRequest request) {
        return request.getRequestURI().substring(request.getContextPath().length());
    }

    private void problem(HttpServletResponse response, HttpStatus status, String code, String detail)
            throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write(jsonMapper.writeValueAsString(GlobalExceptionHandler.problem(status, code, detail)));
    }
}
