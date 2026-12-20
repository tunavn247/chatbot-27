package com.tuna.chatbot.platform.identity;

import com.tuna.chatbot.platform.audit.AuditActor;
import com.tuna.chatbot.platform.audit.AuditLog;
import com.tuna.chatbot.platform.audit.AuditTarget;
import com.tuna.chatbot.platform.identity.domain.PasswordResetToken;
import com.tuna.chatbot.platform.identity.domain.RefreshToken;
import com.tuna.chatbot.platform.identity.domain.User;
import com.tuna.chatbot.platform.identity.internal.PasswordResetTokenRepository;
import com.tuna.chatbot.platform.identity.internal.RefreshTokenRepository;
import com.tuna.chatbot.platform.identity.internal.UserRepository;
import com.tuna.chatbot.platform.shared.config.AppProperties;
import com.tuna.chatbot.platform.shared.error.ApiException;
import com.tuna.chatbot.platform.shared.id.Ids;
import com.tuna.chatbot.platform.shared.mail.MailProperties;
import com.tuna.chatbot.platform.shared.mail.Mailer;
import com.tuna.chatbot.platform.shared.security.JwtTokenService;
import com.tuna.chatbot.platform.workspace.WorkspaceService;
import com.tuna.chatbot.platform.workspace.WorkspaceService.Membership;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class IdentityService {

    public record UserInfo(UUID id, String email, String displayName) {}

    public record WorkspaceInfo(UUID id, String name) {}

    /** Kết quả đăng nhập: access token cho body, refresh token (raw) chỉ để đặt cookie HttpOnly. */
    public record Session(
            String accessToken,
            long expiresIn,
            String refreshToken,
            long refreshMaxAgeSeconds,
            UserInfo user,
            WorkspaceInfo workspace,
            String role) {}

    private final UserRepository users;
    private final RefreshTokenRepository refreshTokens;
    private final WorkspaceService workspaceService;
    private final JwtTokenService jwtTokenService;
    private final PasswordEncoder passwordEncoder;
    private final AppProperties properties;
    private final PasswordResetTokenRepository resetTokens;
    private final Mailer mailer;
    private final MailProperties links;
    private final IdentityProperties identityProperties;
    private final AuditLog audit;
    private final SecureRandom random = new SecureRandom();

    public IdentityService(
            UserRepository users,
            RefreshTokenRepository refreshTokens,
            WorkspaceService workspaceService,
            JwtTokenService jwtTokenService,
            PasswordEncoder passwordEncoder,
            AppProperties properties,
            PasswordResetTokenRepository resetTokens,
            Mailer mailer,
            MailProperties links,
            IdentityProperties identityProperties,
            AuditLog audit) {
        this.users = users;
        this.refreshTokens = refreshTokens;
        this.workspaceService = workspaceService;
        this.jwtTokenService = jwtTokenService;
        this.passwordEncoder = passwordEncoder;
        this.properties = properties;
        this.resetTokens = resetTokens;
        this.mailer = mailer;
        this.links = links;
        this.identityProperties = identityProperties;
        this.audit = audit;
    }

    /** CF-45: ghi nhật ký với người thao tác tường minh (luồng đăng nhập/đăng ký chưa có JWT). */
    private void audit(User user, UUID workspaceId, String action, Map<String, ?> details) {
        audit.record(new AuditActor(user.getId(), user.getEmail()), workspaceId, action, null, details);
    }

    @Transactional
    public Session register(String email, String password, String displayName) {
        String normalized = email.trim().toLowerCase(Locale.ROOT);
        if (users.findByEmailIgnoreCase(normalized).isPresent()) {
            throw ApiException.conflict("email_taken", "Email đã được sử dụng");
        }
        User user = users.save(new User(normalized, passwordEncoder.encode(password), displayName.trim()));
        Membership membership =
                workspaceService.createPersonalWorkspace(user.getId(), "Workspace của " + user.getDisplayName());
        audit.record(
                new AuditActor(user.getId(), user.getEmail()),
                membership.workspaceId(),
                "workspace.created",
                AuditTarget.of("workspace", membership.workspaceId(), membership.workspaceName()),
                Map.of());
        return startSession(user, membership, Ids.newId());
    }

    @Transactional
    public Session login(String email, String password) {
        User user = users.findByEmailIgnoreCase(email.trim())
                .filter(u -> passwordEncoder.matches(password, u.getPasswordHash()))
                .orElseThrow(() -> ApiException.unauthorized("invalid_credentials", "Email hoặc mật khẩu không đúng"));
        Membership membership = membershipOf(user);
        audit(user, membership.workspaceId(), "auth.login", Map.of());
        return startSession(user, membership, Ids.newId());
    }

    /**
     * Rotation: token cũ bị thu hồi, token mới cùng family. Dùng lại token đã thu hồi ⇒ thu hồi cả family,
     * trừ khi trong cửa sổ {@code refreshReuseGrace} và family còn token sống (nhiều tab refresh đồng thời).
     */
    @Transactional(noRollbackFor = ApiException.class)
    public Session refresh(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            throw ApiException.unauthorized("refresh_missing", "Phiên đăng nhập đã hết hạn");
        }
        RefreshToken token = refreshTokens
                .findByTokenHash(sha256(rawRefreshToken))
                .orElseThrow(() -> ApiException.unauthorized("refresh_invalid", "Phiên đăng nhập không hợp lệ"));
        Instant now = Instant.now();
        if (token.isRevoked()) {
            boolean concurrentRotation = token.revokedWithin(properties.jwt().refreshReuseGrace(), now)
                    && refreshTokens.existsByFamilyIdAndRevokedAtIsNull(token.getFamilyId());
            if (!concurrentRotation) {
                refreshTokens.revokeFamily(token.getFamilyId(), now);
                throw ApiException.unauthorized("refresh_reused", "Phiên đăng nhập đã bị thu hồi");
            }
        } else if (token.isExpired(now)) {
            throw ApiException.unauthorized("refresh_expired", "Phiên đăng nhập đã hết hạn");
        } else {
            token.revoke();
        }
        User user = users.findById(token.getUserId())
                .orElseThrow(() -> ApiException.unauthorized("refresh_invalid", "Tài khoản không tồn tại"));
        // Giữ workspace của phiên (CF-01); bị xoá khỏi workspace đó ⇒ về workspace mặc định.
        Membership membership = token.getWorkspaceId() == null
                ? membershipOf(user)
                : workspaceService
                        .membership(user.getId(), token.getWorkspaceId())
                        .orElseGet(() -> membershipOf(user));
        return startSession(user, membership, token.getFamilyId());
    }

    @Transactional
    public void logout(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            return;
        }
        refreshTokens
                .findByTokenHash(sha256(rawRefreshToken))
                .ifPresent(t -> refreshTokens.revokeFamily(t.getFamilyId(), Instant.now()));
    }

    /**
     * CF-01: chuyển sang workspace khác mà user là thành viên — xoay refresh token (cùng family nếu cookie hợp lệ của
     * chính user) và phát access token mới mang {@code wid}/{@code role} của workspace đích.
     */
    @Transactional
    public Session switchWorkspace(UUID userId, UUID workspaceId, String rawRefreshToken) {
        User user = users.findById(userId)
                .orElseThrow(() -> ApiException.unauthorized("user_not_found", "Tài khoản không tồn tại"));
        Membership membership =
                workspaceService.membership(userId, workspaceId).orElseThrow(() -> ApiException.notFound("workspace"));
        UUID familyId = Ids.newId();
        if (rawRefreshToken != null && !rawRefreshToken.isBlank()) {
            var current = refreshTokens
                    .findByTokenHash(sha256(rawRefreshToken))
                    .filter(t -> t.getUserId().equals(userId) && !t.isRevoked());
            if (current.isPresent()) {
                current.get().revoke();
                familyId = current.get().getFamilyId();
            }
        }
        audit(user, membership.workspaceId(), "auth.workspace_switched", Map.of());
        return startSession(user, membership, familyId);
    }

    // ------------------------------------------------------------------------------------------------ mật khẩu (CF-03)

    /**
     * Đổi mật khẩu khi đã đăng nhập: thu hồi mọi phiên (mọi thiết bị, mọi workspace) và mọi link đặt lại còn mở, rồi
     * mở phiên mới cho thiết bị hiện tại ở workspace đang dùng.
     */
    @Transactional
    public Session changePassword(UUID userId, UUID workspaceId, String currentPassword, String newPassword) {
        User user = users.findById(userId)
                .orElseThrow(() -> ApiException.unauthorized("user_not_found", "Tài khoản không tồn tại"));
        if (!passwordEncoder.matches(currentPassword, user.getPasswordHash())) {
            // 400 (không phải 401) để client không hiểu nhầm là phiên hết hạn.
            throw ApiException.badRequest("invalid_current_password", "Mật khẩu hiện tại không đúng");
        }
        if (passwordEncoder.matches(newPassword, user.getPasswordHash())) {
            throw ApiException.badRequest("password_unchanged", "Mật khẩu mới phải khác mật khẩu hiện tại");
        }
        setPassword(user, newPassword);
        Membership membership = workspaceService.membership(userId, workspaceId).orElseGet(() -> membershipOf(user));
        audit(user, membership.workspaceId(), "auth.password_changed", Map.of());
        return startSession(user, membership, Ids.newId());
    }

    /**
     * Quên mật khẩu: luôn "thành công" với người gọi dù email có tài khoản hay không (không dò được email); thư gửi nền
     * sau commit nên độ trễ SMTP cũng không lộ. Chưa cấu hình SMTP → 503 (không phụ thuộc email cụ thể nào).
     */
    @Transactional
    public void requestPasswordReset(String email) {
        if (!mailer.configured()) {
            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "mail_not_configured",
                    "Máy chủ chưa cấu hình email — hãy liên hệ quản trị viên để được hỗ trợ đặt lại mật khẩu");
        }
        Optional<User> found = users.findByEmailIgnoreCase(email.trim());
        if (found.isEmpty()) {
            return;
        }
        User user = found.get();
        Instant now = Instant.now();
        boolean coolingDown = resetTokens
                .findTopByUserIdOrderByCreatedAtDesc(user.getId())
                .filter(t -> t.getCreatedAt().isAfter(now.minus(identityProperties.passwordResetCooldown())))
                .isPresent();
        if (coolingDown) {
            return;
        }
        resetTokens.invalidateOpen(user.getId(), now);
        String token = newToken();
        resetTokens.save(
                new PasswordResetToken(user.getId(), sha256(token), now.plus(identityProperties.passwordResetTtl())));
        long minutes = identityProperties.passwordResetTtl().toMinutes();
        mailer.sendAfterCommit(
                user.getEmail(),
                "Đặt lại mật khẩu Tuna Chatbot",
                String.join(
                        "\n",
                        "Chào " + user.getDisplayName() + ",",
                        "",
                        "Có người (hy vọng là bạn) vừa yêu cầu đặt lại mật khẩu cho tài khoản này. Mở liên kết sau"
                                + " trong " + minutes + " phút để đặt mật khẩu mới:",
                        links.tokenLink("/reset-password", token),
                        "",
                        "Nếu không phải bạn, hãy bỏ qua email — mật khẩu hiện tại vẫn giữ nguyên."));
    }

    /** Đặt lại mật khẩu bằng token trong link email; token dùng một lần, mọi phiên đang mở bị thu hồi. */
    @Transactional
    public void resetPassword(String rawToken, String newPassword) {
        PasswordResetToken token = resetTokens
                .findByTokenHash(sha256(rawToken))
                .filter(t -> t.usable(Instant.now()))
                .orElseThrow(IdentityService::invalidResetToken);
        User user = users.findById(token.getUserId()).orElseThrow(IdentityService::invalidResetToken);
        token.markUsed(Instant.now());
        setPassword(user, newPassword);
    }

    private static ApiException invalidResetToken() {
        return ApiException.badRequest("reset_token_invalid", "Liên kết đặt lại mật khẩu không hợp lệ hoặc đã hết hạn");
    }

    /** Đổi hash + đăng xuất mọi thiết bị + vô hiệu link đặt lại còn mở + email thông báo (nếu có SMTP). */
    private void setPassword(User user, String newPassword) {
        Instant now = Instant.now();
        user.changePassword(passwordEncoder.encode(newPassword));
        // Bulk update (flushAutomatically) ghi thay đổi ở trên xuống DB trước khi chạy.
        refreshTokens.revokeAllForUser(user.getId(), now);
        resetTokens.invalidateOpen(user.getId(), now);
        mailer.sendAfterCommit(
                user.getEmail(),
                "Mật khẩu Tuna Chatbot của bạn đã được thay đổi",
                String.join(
                        "\n",
                        "Chào " + user.getDisplayName() + ",",
                        "",
                        "Mật khẩu tài khoản của bạn vừa được thay đổi và mọi phiên đăng nhập cũ đã bị đăng xuất.",
                        "Nếu không phải bạn, hãy dùng chức năng \"Quên mật khẩu\" ngay và báo quản trị viên."));
    }

    /** Workspace user thuộc về — cho bộ chọn workspace. */
    public List<WorkspaceSummary> workspaces(UUID userId) {
        return workspaceService.memberships(userId).stream()
                .map(m -> new WorkspaceSummary(m.workspaceId(), m.workspaceName(), m.role()))
                .toList();
    }

    public record WorkspaceSummary(UUID id, String name, String role) {}

    /** Tra cứu thông tin công khai của user (tên, email) — cho danh sách thành viên. */
    @Transactional(readOnly = true)
    public Map<UUID, UserInfo> users(Collection<UUID> ids) {
        return users.findByIdIn(ids).stream()
                .collect(Collectors.toMap(User::getId, u -> new UserInfo(u.getId(), u.getEmail(), u.getDisplayName())));
    }

    @Transactional(readOnly = true)
    public Optional<UserInfo> userByEmail(String email) {
        return users.findByEmailIgnoreCase(email.trim())
                .map(u -> new UserInfo(u.getId(), u.getEmail(), u.getDisplayName()));
    }

    /** Thu hồi mọi refresh token của user trong workspace (bị xoá / đổi vai trò — CF-01). */
    @Transactional
    public void revokeSessions(UUID userId, UUID workspaceId) {
        refreshTokens.revokeForWorkspace(userId, workspaceId, Instant.now());
    }

    public record Profile(UserInfo user, WorkspaceInfo workspace, String role) {}

    @Transactional(readOnly = true)
    public Profile profile(UUID userId, UUID workspaceId) {
        UserInfo user = users.findById(userId)
                .map(u -> new UserInfo(u.getId(), u.getEmail(), u.getDisplayName()))
                .orElseThrow(() -> ApiException.unauthorized("user_not_found", "Tài khoản không tồn tại"));
        Membership membership = workspaceService
                .membership(userId, workspaceId)
                .orElseThrow(() -> ApiException.unauthorized("no_workspace", "Không còn quyền truy cập workspace"));
        return new Profile(
                user, new WorkspaceInfo(membership.workspaceId(), membership.workspaceName()), membership.role());
    }

    private Membership membershipOf(User user) {
        return workspaceService
                .primaryMembership(user.getId())
                .orElseThrow(() -> ApiException.unauthorized("no_workspace", "Tài khoản chưa thuộc workspace nào"));
    }

    private Session startSession(User user, Membership membership, UUID familyId) {
        JwtTokenService.AccessToken access =
                jwtTokenService.issue(user.getId(), membership.workspaceId(), membership.role(), user.getEmail());
        String rawRefresh = newToken();
        Instant expiresAt = Instant.now().plus(properties.jwt().refreshTtl());
        refreshTokens.save(
                new RefreshToken(user.getId(), membership.workspaceId(), sha256(rawRefresh), familyId, expiresAt));
        return new Session(
                access.value(),
                access.expiresInSeconds(),
                rawRefresh,
                properties.jwt().refreshTtl().toSeconds(),
                new UserInfo(user.getId(), user.getEmail(), user.getDisplayName()),
                new WorkspaceInfo(membership.workspaceId(), membership.workspaceName()),
                membership.role());
    }

    /** 256 bit ngẫu nhiên, base64url. */
    private String newToken() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
