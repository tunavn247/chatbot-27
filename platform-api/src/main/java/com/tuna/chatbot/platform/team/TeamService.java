package com.tuna.chatbot.platform.team;

import com.tuna.chatbot.platform.audit.AuditLog;
import com.tuna.chatbot.platform.audit.AuditTarget;
import com.tuna.chatbot.platform.identity.IdentityService;
import com.tuna.chatbot.platform.identity.IdentityService.UserInfo;
import com.tuna.chatbot.platform.shared.error.ApiException;
import com.tuna.chatbot.platform.shared.mail.MailProperties;
import com.tuna.chatbot.platform.shared.security.CurrentUser;
import com.tuna.chatbot.platform.shared.security.Roles;
import com.tuna.chatbot.platform.team.domain.Invitation;
import com.tuna.chatbot.platform.team.internal.InvitationMailer;
import com.tuna.chatbot.platform.team.internal.InvitationRepository;
import com.tuna.chatbot.platform.workspace.WorkspaceService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * CF-01: thành viên & lời mời của workspace hiện tại.
 *
 * <p>Quy tắc: ADMIN mời/xoá MEMBER; chỉ OWNER mời ADMIN, đổi vai trò, xoá ADMIN. Không ai đổi/xoá OWNER hay chính
 * mình. Vai trò của người thao tác đọc lại từ DB (không tin claim JWT có thể cũ tới 15 phút). Đổi vai trò / xoá ⇒ thu
 * hồi refresh token của người đó trong workspace.
 */
@Service
public class TeamService {

    private static final Set<String> ASSIGNABLE = Set.of(Roles.ADMIN, Roles.MEMBER);
    private static final Map<String, String> ROLE_LABELS =
            Map.of(Roles.OWNER, "Chủ sở hữu", Roles.ADMIN, "Quản trị viên", Roles.MEMBER, "Thành viên");

    public record MemberView(UUID userId, String email, String displayName, String role, Instant joinedAt) {}

    public record InvitationView(
            UUID id, String email, String role, String status, Instant expiresAt, Instant createdAt) {}

    /** {@code inviteUrl} chỉ trả một lần lúc tạo (chứa token) — danh sách lời mời không có. */
    public record CreatedInvitation(InvitationView invitation, String inviteUrl, boolean emailSent) {}

    public record InvitationPreview(
            String workspaceName, String email, String role, String invitedBy, Instant expiresAt, String status) {}

    public record AcceptedInvitation(UUID workspaceId, String workspaceName, String role) {}

    private final InvitationRepository invitations;
    private final WorkspaceService workspaces;
    private final IdentityService identity;
    private final InvitationMailer mailer;
    private final TeamProperties properties;
    private final MailProperties links;
    private final AuditLog audit;
    private final SecureRandom random = new SecureRandom();

    public TeamService(
            InvitationRepository invitations,
            WorkspaceService workspaces,
            IdentityService identity,
            InvitationMailer mailer,
            TeamProperties properties,
            MailProperties links,
            AuditLog audit) {
        this.invitations = invitations;
        this.workspaces = workspaces;
        this.identity = identity;
        this.mailer = mailer;
        this.properties = properties;
        this.links = links;
        this.audit = audit;
    }

    // ------------------------------------------------------------------------------------------------ thành viên

    @Transactional(readOnly = true)
    public List<MemberView> members(CurrentUser actor) {
        requireAdmin(actor);
        var members = workspaces.members(actor.workspaceId());
        Map<UUID, UserInfo> users = identity.users(
                members.stream().map(WorkspaceService.Member::userId).toList());
        return members.stream()
                .filter(m -> users.containsKey(m.userId()))
                .map(m -> {
                    UserInfo u = users.get(m.userId());
                    return new MemberView(u.id(), u.email(), u.displayName(), m.role(), m.joinedAt());
                })
                .toList();
    }

    @Transactional
    public void changeRole(CurrentUser actor, UUID userId, String newRole) {
        String role = assignable(newRole);
        if (!Roles.OWNER.equals(requireAdmin(actor))) {
            throw ApiException.forbidden("owner_required", "Chỉ chủ sở hữu được đổi vai trò thành viên");
        }
        String current = requireOtherMember(actor, userId, "Không thể tự đổi vai trò của mình");
        if (Roles.OWNER.equals(current)) {
            throw ApiException.forbidden("owner_immutable", "Không thể đổi vai trò của chủ sở hữu");
        }
        if (!current.equals(role)) {
            workspaces.changeRole(actor.workspaceId(), userId, role);
            identity.revokeSessions(userId, actor.workspaceId());
            audit.record(
                    actor.workspaceId(), "member.role_changed", member(userId), Map.of("from", current, "to", role));
        }
    }

    @Transactional
    public void removeMember(CurrentUser actor, UUID userId) {
        String actorRole = requireAdmin(actor);
        String current = requireOtherMember(actor, userId, "Không thể tự xoá mình khỏi workspace");
        if (Roles.OWNER.equals(current)) {
            throw ApiException.forbidden("owner_immutable", "Không thể xoá chủ sở hữu");
        }
        if (Roles.ADMIN.equals(current) && !Roles.OWNER.equals(actorRole)) {
            throw ApiException.forbidden("owner_required", "Chỉ chủ sở hữu được xoá quản trị viên");
        }
        AuditTarget target = member(userId);
        workspaces.removeMember(actor.workspaceId(), userId);
        identity.revokeSessions(userId, actor.workspaceId());
        audit.record(actor.workspaceId(), "member.removed", target, Map.of("role", current));
    }

    private AuditTarget member(UUID userId) {
        String email = identity.users(List.of(userId)).values().stream()
                .findFirst()
                .map(UserInfo::email)
                .orElse(null);
        return AuditTarget.of("member", userId, email);
    }

    // ------------------------------------------------------------------------------------------------ lời mời

    @Transactional(readOnly = true)
    public List<InvitationView> invitations(CurrentUser actor) {
        requireAdmin(actor);
        Instant now = Instant.now();
        return invitations.findTop100ByWorkspaceIdOrderByCreatedAtDesc(actor.workspaceId()).stream()
                .map(i -> view(i, now))
                .toList();
    }

    @Transactional
    public CreatedInvitation invite(CurrentUser actor, String rawEmail, String rawRole) {
        String actorRole = requireAdmin(actor);
        String role = assignable(rawRole);
        if (Roles.ADMIN.equals(role) && !Roles.OWNER.equals(actorRole)) {
            throw ApiException.forbidden("owner_required", "Chỉ chủ sở hữu được mời quản trị viên");
        }
        String email = rawEmail.trim().toLowerCase(Locale.ROOT);
        boolean alreadyMember = identity.userByEmail(email)
                .flatMap(u -> workspaces.role(actor.workspaceId(), u.id()))
                .isPresent();
        if (alreadyMember) {
            throw ApiException.conflict("already_member", "Người này đã là thành viên của workspace");
        }
        // Mời lại = thu hồi lời mời cũ (index duy nhất cho lời mời đang mở). Flush trước khi insert.
        invitations.findOpen(actor.workspaceId(), email).forEach(Invitation::revoke);
        invitations.flush();

        String token = newToken();
        Invitation invitation = invitations.save(new Invitation(
                actor.workspaceId(),
                email,
                role,
                sha256(token),
                actor.userId(),
                Instant.now().plus(properties.invitationTtl())));
        audit.record(
                actor.workspaceId(),
                "invitation.created",
                AuditTarget.of("invitation", invitation.getId(), email),
                Map.of("role", role));
        String link = links.tokenLink("/invite", token);
        String workspaceName = workspaces.workspaceName(actor.workspaceId()).orElse("workspace");
        String inviter = identity.users(List.of(actor.userId())).values().stream()
                .findFirst()
                .map(UserInfo::displayName)
                .orElse("Quản trị viên");
        boolean sent = mailer.send(email, workspaceName, inviter, ROLE_LABELS.get(role), link);
        return new CreatedInvitation(view(invitation, Instant.now()), link, sent);
    }

    @Transactional
    public void revokeInvitation(CurrentUser actor, UUID invitationId) {
        requireAdmin(actor);
        Invitation invitation = invitations
                .findByIdAndWorkspaceId(invitationId, actor.workspaceId())
                .orElseThrow(() -> ApiException.notFound("lời mời"));
        invitation.revoke();
        audit.record(
                actor.workspaceId(),
                "invitation.revoked",
                AuditTarget.of("invitation", invitation.getId(), invitation.getEmail()),
                Map.of("role", invitation.getRole()));
    }

    /** Thông tin lời mời cho trang chấp nhận — ai giữ token cũng xem được (token đủ mạnh, 256-bit). */
    @Transactional(readOnly = true)
    public InvitationPreview preview(String token) {
        Invitation invitation = byToken(token);
        String inviter = invitation.getInvitedBy() == null
                ? null
                : identity.users(List.of(invitation.getInvitedBy())).values().stream()
                        .findFirst()
                        .map(UserInfo::displayName)
                        .orElse(null);
        return new InvitationPreview(
                workspaces.workspaceName(invitation.getWorkspaceId()).orElse("workspace"),
                invitation.getEmail(),
                invitation.getRole(),
                inviter,
                invitation.getExpiresAt(),
                invitation.status(Instant.now()).name());
    }

    @Transactional
    public AcceptedInvitation accept(CurrentUser user, String token) {
        Invitation invitation = byToken(token);
        UUID workspaceId = invitation.getWorkspaceId();
        switch (invitation.status(Instant.now())) {
            case EXPIRED -> throw new ApiException(HttpStatus.GONE, "invitation_expired", "Lời mời đã hết hạn");
            case REVOKED -> throw new ApiException(HttpStatus.GONE, "invitation_revoked", "Lời mời đã bị thu hồi");
            case ACCEPTED -> {
                // Bấm lại link sau khi đã tham gia: trả về workspace (idempotent); người khác dùng lại → từ chối.
                return workspaces
                        .role(workspaceId, user.userId())
                        .map(role -> accepted(workspaceId, role))
                        .orElseThrow(
                                () -> new ApiException(HttpStatus.GONE, "invitation_used", "Lời mời đã được sử dụng"));
            }
            case PENDING -> {}
        }
        String email = identity.users(List.of(user.userId())).values().stream()
                .findFirst()
                .map(UserInfo::email)
                .orElseThrow(() -> ApiException.unauthorized("user_not_found", "Tài khoản không tồn tại"));
        if (!email.equalsIgnoreCase(invitation.getEmail())) {
            throw ApiException.forbidden(
                    "invitation_email_mismatch",
                    "Lời mời dành cho " + invitation.getEmail() + " — hãy đăng nhập bằng email đó");
        }
        workspaces.addMember(workspaceId, user.userId(), invitation.getRole()); // đã là thành viên ⇒ giữ vai trò cũ
        invitation.accept(user.userId());
        // Người thao tác = người được mời (JWT của workspace cũ); bản ghi thuộc workspace được mời.
        audit.record(
                workspaceId,
                "invitation.accepted",
                AuditTarget.of("invitation", invitation.getId(), invitation.getEmail()),
                Map.of("role", invitation.getRole()));
        return accepted(workspaceId, workspaces.role(workspaceId, user.userId()).orElse(invitation.getRole()));
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private AcceptedInvitation accepted(UUID workspaceId, String role) {
        return new AcceptedInvitation(
                workspaceId, workspaces.workspaceName(workspaceId).orElse("workspace"), role);
    }

    private Invitation byToken(String token) {
        if (token == null || token.isBlank()) {
            throw ApiException.notFound("lời mời");
        }
        return invitations.findByTokenHash(sha256(token.trim())).orElseThrow(() -> ApiException.notFound("lời mời"));
    }

    /** Vai trò hiện tại (từ DB) của người thao tác; phải là OWNER/ADMIN. */
    private String requireAdmin(CurrentUser actor) {
        String role = workspaces.role(actor.workspaceId(), actor.userId()).orElse(null);
        if (!Roles.isAdmin(role)) {
            throw ApiException.forbidden("forbidden", "Bạn không có quyền thực hiện thao tác này");
        }
        return role;
    }

    private String requireOtherMember(CurrentUser actor, UUID userId, String selfMessage) {
        if (actor.userId().equals(userId)) {
            throw ApiException.badRequest("cannot_change_self", selfMessage);
        }
        return workspaces.role(actor.workspaceId(), userId).orElseThrow(() -> ApiException.notFound("thành viên"));
    }

    private static String assignable(String rawRole) {
        String role = rawRole == null ? "" : rawRole.trim().toUpperCase(Locale.ROOT);
        if (!ASSIGNABLE.contains(role)) {
            throw ApiException.badRequest("invalid_role", "Vai trò phải là ADMIN hoặc MEMBER");
        }
        return role;
    }

    private static InvitationView view(Invitation i, Instant now) {
        return new InvitationView(
                i.getId(), i.getEmail(), i.getRole(), i.status(now).name(), i.getExpiresAt(), i.getCreatedAt());
    }

    private String newToken() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String sha256(String value) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
