package com.tuna.chatbot.platform.team.api;

import com.tuna.chatbot.platform.shared.security.CurrentUser;
import com.tuna.chatbot.platform.team.TeamService;
import com.tuna.chatbot.platform.team.TeamService.AcceptedInvitation;
import com.tuna.chatbot.platform.team.TeamService.CreatedInvitation;
import com.tuna.chatbot.platform.team.TeamService.InvitationPreview;
import com.tuna.chatbot.platform.team.TeamService.InvitationView;
import com.tuna.chatbot.platform.team.TeamService.MemberView;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * CF-01. {@code /workspace/**}: quản trị thành viên của workspace hiện tại (OWNER/ADMIN — SecurityConfig).
 * {@code /invitations/**}: người được mời (mọi vai trò) xem và chấp nhận lời mời; token đi trong body, không lên URL.
 */
@Tag(name = "team")
@RestController
@RequestMapping("/api/v1")
public class TeamController {

    public record RoleRequest(@NotBlank @Size(max = 20) String role) {}

    public record InviteRequest(
            @NotBlank @Email @Size(max = 254) String email,
            @NotBlank @Size(max = 20) String role) {}

    public record TokenRequest(@NotBlank @Size(max = 200) String token) {}

    private final TeamService team;

    public TeamController(TeamService team) {
        this.team = team;
    }

    @GetMapping("/workspace/members")
    public List<MemberView> members(CurrentUser user) {
        return team.members(user);
    }

    @PutMapping("/workspace/members/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changeRole(CurrentUser user, @PathVariable UUID id, @Valid @RequestBody RoleRequest request) {
        team.changeRole(user, id, request.role());
    }

    @DeleteMapping("/workspace/members/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeMember(CurrentUser user, @PathVariable UUID id) {
        team.removeMember(user, id);
    }

    @GetMapping("/workspace/invitations")
    public List<InvitationView> invitations(CurrentUser user) {
        return team.invitations(user);
    }

    @PostMapping("/workspace/invitations")
    @ResponseStatus(HttpStatus.CREATED)
    public CreatedInvitation invite(CurrentUser user, @Valid @RequestBody InviteRequest request) {
        return team.invite(user, request.email(), request.role());
    }

    @DeleteMapping("/workspace/invitations/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revokeInvitation(CurrentUser user, @PathVariable UUID id) {
        team.revokeInvitation(user, id);
    }

    @PostMapping("/invitations/preview")
    public InvitationPreview preview(CurrentUser user, @Valid @RequestBody TokenRequest request) {
        return team.preview(request.token());
    }

    @PostMapping("/invitations/accept")
    public AcceptedInvitation accept(CurrentUser user, @Valid @RequestBody TokenRequest request) {
        return team.accept(user, request.token());
    }
}
