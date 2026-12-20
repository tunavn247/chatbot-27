package com.tuna.chatbot.platform.identity.api;

import com.tuna.chatbot.platform.identity.IdentityService;
import com.tuna.chatbot.platform.identity.IdentityService.Profile;
import com.tuna.chatbot.platform.identity.IdentityService.Session;
import com.tuna.chatbot.platform.identity.IdentityService.UserInfo;
import com.tuna.chatbot.platform.identity.IdentityService.WorkspaceInfo;
import com.tuna.chatbot.platform.identity.IdentityService.WorkspaceSummary;
import com.tuna.chatbot.platform.shared.config.AppProperties;
import com.tuna.chatbot.platform.shared.security.CurrentUser;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "auth")
@RestController
@RequestMapping("/api/v1")
public class AuthController {

    static final String REFRESH_COOKIE = "refresh_token";
    static final String REFRESH_PATH = "/api/v1/auth";

    public record RegisterRequest(
            @NotBlank @Email @Size(max = 254) String email,
            @NotBlank @Size(min = 8, max = 128) String password,
            @NotBlank @Size(max = 100) String displayName) {}

    public record LoginRequest(
            @NotBlank String email, @NotBlank String password) {}

    public record SwitchWorkspaceRequest(@NotNull UUID workspaceId) {}

    public record ChangePasswordRequest(
            @NotBlank String currentPassword,
            @NotBlank @Size(min = 8, max = 128) String newPassword) {}

    public record ForgotPasswordRequest(
            @NotBlank @Email @Size(max = 254) String email) {}

    public record ResetPasswordRequest(
            @NotBlank @Size(max = 200) String token,
            @NotBlank @Size(min = 8, max = 128) String newPassword) {}

    public record AuthResponse(
            String accessToken, long expiresIn, UserInfo user, WorkspaceInfo workspace, String role) {}

    private final IdentityService identityService;
    private final AppProperties properties;

    public AuthController(IdentityService identityService, AppProperties properties) {
        this.identityService = identityService;
        this.properties = properties;
    }

    @PostMapping("/auth/register")
    public ResponseEntity<AuthResponse> register(@Valid @RequestBody RegisterRequest request) {
        Session session = identityService.register(request.email(), request.password(), request.displayName());
        return withCookie(HttpStatus.CREATED, session);
    }

    @PostMapping("/auth/login")
    public ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest request) {
        return withCookie(HttpStatus.OK, identityService.login(request.email(), request.password()));
    }

    @PostMapping("/auth/refresh")
    public ResponseEntity<AuthResponse> refresh(@CookieValue(name = REFRESH_COOKIE, required = false) String token) {
        return withCookie(HttpStatus.OK, identityService.refresh(token));
    }

    @PostMapping("/auth/logout")
    public ResponseEntity<Void> logout(@CookieValue(name = REFRESH_COOKIE, required = false) String token) {
        identityService.logout(token);
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, cookie("", Duration.ZERO).toString())
                .build();
    }

    /** CF-01: đổi workspace đang làm việc — trả phiên mới (access token + cookie refresh xoay vòng). */
    @PostMapping("/auth/switch-workspace")
    public ResponseEntity<AuthResponse> switchWorkspace(
            CurrentUser currentUser,
            @Valid @RequestBody SwitchWorkspaceRequest request,
            @CookieValue(name = REFRESH_COOKIE, required = false) String token) {
        return withCookie(
                HttpStatus.OK, identityService.switchWorkspace(currentUser.userId(), request.workspaceId(), token));
    }

    /** CF-03: đổi mật khẩu — đăng xuất mọi thiết bị khác, trả phiên mới cho thiết bị hiện tại. */
    @PostMapping("/auth/change-password")
    public ResponseEntity<AuthResponse> changePassword(
            CurrentUser currentUser, @Valid @RequestBody ChangePasswordRequest request) {
        return withCookie(
                HttpStatus.OK,
                identityService.changePassword(
                        currentUser.userId(),
                        currentUser.workspaceId(),
                        request.currentPassword(),
                        request.newPassword()));
    }

    /** CF-03: luôn 202 dù email có tài khoản hay không. */
    @PostMapping("/auth/password/forgot")
    public ResponseEntity<Void> forgotPassword(@Valid @RequestBody ForgotPasswordRequest request) {
        identityService.requestPasswordReset(request.email());
        return ResponseEntity.accepted().build();
    }

    @PostMapping("/auth/password/reset")
    public ResponseEntity<Void> resetPassword(@Valid @RequestBody ResetPasswordRequest request) {
        identityService.resetPassword(request.token(), request.newPassword());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/workspaces")
    public List<WorkspaceSummary> workspaces(CurrentUser currentUser) {
        return identityService.workspaces(currentUser.userId());
    }

    @GetMapping("/me")
    public Profile me(CurrentUser currentUser) {
        return identityService.profile(currentUser.userId(), currentUser.workspaceId());
    }

    private ResponseEntity<AuthResponse> withCookie(HttpStatus status, Session session) {
        ResponseCookie cookie = cookie(session.refreshToken(), Duration.ofSeconds(session.refreshMaxAgeSeconds()));
        AuthResponse body = new AuthResponse(
                session.accessToken(), session.expiresIn(), session.user(), session.workspace(), session.role());
        return ResponseEntity.status(status)
                .header(HttpHeaders.SET_COOKIE, cookie.toString())
                .body(body);
    }

    private ResponseCookie cookie(String value, Duration maxAge) {
        return ResponseCookie.from(REFRESH_COOKIE, value)
                .httpOnly(true)
                .secure(properties.cookieSecure())
                .sameSite("Strict")
                .path(REFRESH_PATH)
                .maxAge(maxAge)
                .build();
    }
}
