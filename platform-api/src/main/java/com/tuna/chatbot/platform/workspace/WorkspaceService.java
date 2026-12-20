package com.tuna.chatbot.platform.workspace;

import com.tuna.chatbot.platform.shared.error.ApiException;
import com.tuna.chatbot.platform.workspace.domain.Workspace;
import com.tuna.chatbot.platform.workspace.domain.WorkspaceMember;
import com.tuna.chatbot.platform.workspace.domain.WorkspaceRole;
import com.tuna.chatbot.platform.workspace.internal.WorkspaceMemberRepository;
import com.tuna.chatbot.platform.workspace.internal.WorkspaceRepository;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** API public của module workspace. */
@Service
public class WorkspaceService {

    public record Membership(UUID workspaceId, String workspaceName, String role) {}

    /** Thành viên của một workspace (CF-01). */
    public record Member(UUID userId, String role, Instant joinedAt) {}

    private final WorkspaceRepository workspaces;
    private final WorkspaceMemberRepository members;

    public WorkspaceService(WorkspaceRepository workspaces, WorkspaceMemberRepository members) {
        this.workspaces = workspaces;
        this.members = members;
    }

    @Transactional
    public Membership createPersonalWorkspace(UUID userId, String name) {
        Workspace workspace = workspaces.save(new Workspace(name));
        members.save(new WorkspaceMember(workspace.getId(), userId, WorkspaceRole.OWNER));
        return new Membership(workspace.getId(), workspace.getName(), WorkspaceRole.OWNER.name());
    }

    /** Workspace mặc định của user (M0: workspace cá nhân; M2 thêm chuyển workspace — CF-01). */
    @Transactional(readOnly = true)
    public Optional<Membership> primaryMembership(UUID userId) {
        return members.findByUserId(userId).stream().findFirst().flatMap(this::toMembership);
    }

    @Transactional(readOnly = true)
    public Optional<Membership> membership(UUID userId, UUID workspaceId) {
        return members.findById(new WorkspaceMember.Key(workspaceId, userId)).flatMap(this::toMembership);
    }

    @Transactional(readOnly = true)
    public Optional<String> workspaceName(UUID workspaceId) {
        return workspaces.findById(workspaceId).map(Workspace::getName);
    }

    /** Mọi workspace user thuộc về (cũ nhất trước — workspace cá nhân). */
    @Transactional(readOnly = true)
    public List<Membership> memberships(UUID userId) {
        return members.findByUserId(userId).stream()
                .map(this::toMembership)
                .flatMap(Optional::stream)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<Member> members(UUID workspaceId) {
        return members.findByWorkspaceId(workspaceId).stream()
                .map(m -> new Member(m.getUserId(), m.getRole().name(), m.getCreatedAt()))
                .toList();
    }

    @Transactional(readOnly = true)
    public Optional<String> role(UUID workspaceId, UUID userId) {
        return members.findById(new WorkspaceMember.Key(workspaceId, userId))
                .map(m -> m.getRole().name());
    }

    /** Thêm thành viên; trả {@code false} nếu đã là thành viên (giữ nguyên vai trò). */
    @Transactional
    public boolean addMember(UUID workspaceId, UUID userId, String role) {
        WorkspaceMember.Key key = new WorkspaceMember.Key(workspaceId, userId);
        if (members.existsById(key)) {
            return false;
        }
        members.save(new WorkspaceMember(workspaceId, userId, WorkspaceRole.valueOf(role)));
        return true;
    }

    @Transactional
    public void changeRole(UUID workspaceId, UUID userId, String role) {
        members.findById(new WorkspaceMember.Key(workspaceId, userId))
                .orElseThrow(() -> ApiException.notFound("thành viên"))
                .changeRole(WorkspaceRole.valueOf(role));
    }

    @Transactional
    public void removeMember(UUID workspaceId, UUID userId) {
        members.deleteById(new WorkspaceMember.Key(workspaceId, userId));
    }

    private Optional<Membership> toMembership(WorkspaceMember m) {
        return workspaces
                .findById(m.getWorkspaceId())
                .map(w -> new Membership(w.getId(), w.getName(), m.getRole().name()));
    }
}
