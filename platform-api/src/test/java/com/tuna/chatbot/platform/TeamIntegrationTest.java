package com.tuna.chatbot.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

/** CF-01: mời thành viên, chấp nhận, chuyển workspace, quy tắc vai trò, thu hồi phiên khi bị xoá/đổi vai trò. */
class TeamIntegrationTest extends IntegrationTestSupport {

    private String workspaceOf(Session s) throws Exception {
        return json.readTree(getOk(s, "/api/v1/me")).get("workspace").get("id").asString();
    }

    private String userIdOf(Session s) throws Exception {
        return json.readTree(getOk(s, "/api/v1/me")).get("user").get("id").asString();
    }

    private Session switchTo(Session s, String workspaceId) throws Exception {
        MvcResult result = mvc.perform(post("/api/v1/auth/switch-workspace")
                        .header("Authorization", "Bearer " + s.token())
                        .cookie(s.refresh())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("workspaceId", workspaceId))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.workspace.id").value(workspaceId))
                .andReturn();
        return new Session(read(result, "accessToken"), result.getResponse().getCookie("refresh_token"));
    }

    private MvcResult refresh(Cookie cookie) throws Exception {
        return mvc.perform(post("/api/v1/auth/refresh").cookie(cookie)).andReturn();
    }

    @Test
    void inviteAcceptSwitchAndManageMembers() throws Exception {
        Session owner = register("owner-" + UUID.randomUUID() + "@example.com");
        String teamWs = workspaceOf(owner);

        // --- mời: link có token ở fragment, danh sách không lộ token, không có SMTP ⇒ emailSent=false
        String email = "Invitee-" + UUID.randomUUID() + "@Example.com";
        String created =
                postJson(owner, "/api/v1/workspace/invitations", Map.of("email", email, "role", "MEMBER"), 201);
        assertThat(json.readTree(created).get("inviteUrl").asString())
                .startsWith("http://localhost:3000/invite#token=");
        assertThat(json.readTree(created).get("emailSent").asBoolean()).isFalse();
        String firstInvitation =
                json.readTree(created).get("invitation").get("id").asString();
        String token = inviteToken(owner, email, "MEMBER"); // mời lại ⇒ lời mời đầu bị thu hồi
        String invitations = getOk(owner, "/api/v1/workspace/invitations");
        assertThat(invitations)
                .doesNotContain(token)
                .contains("\"status\":\"REVOKED\"")
                .contains(firstInvitation);
        assertThat(json.readTree(invitations).get(0).get("email").asString()).isEqualTo(email.toLowerCase());

        // --- người khác giữ token: xem được nhưng không chấp nhận được
        Session stranger = register("stranger-" + UUID.randomUUID() + "@example.com");
        postJson(stranger, "/api/v1/invitations/preview", Map.of("token", token), 200);
        mvc.perform(post("/api/v1/invitations/accept")
                        .header("Authorization", "Bearer " + stranger.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("token", token))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("invitation_email_mismatch"));
        postJson(stranger, "/api/v1/invitations/preview", Map.of("token", "khong-ton-tai"), 404);

        // --- người được mời đăng ký (email khác hoa/thường), xem, chấp nhận (2 lần — idempotent)
        Session invitee = register(email.toLowerCase());
        String preview = postJson(invitee, "/api/v1/invitations/preview", Map.of("token", token), 200);
        assertThat(json.readTree(preview).get("status").asString()).isEqualTo("PENDING");
        assertThat(json.readTree(preview).get("role").asString()).isEqualTo("MEMBER");
        for (int i = 0; i < 2; i++) {
            String accepted = postJson(invitee, "/api/v1/invitations/accept", Map.of("token", token), 200);
            assertThat(json.readTree(accepted).get("workspaceId").asString()).isEqualTo(teamWs);
            assertThat(json.readTree(accepted).get("role").asString()).isEqualTo("MEMBER");
        }
        assertThat(listSize(invitee, "/api/v1/workspaces")).isEqualTo(2);
        postJson(owner, "/api/v1/workspace/invitations", Map.of("email", email, "role", "MEMBER"), 409);

        // --- chuyển workspace: MEMBER chỉ chat; refresh giữ workspace đã chọn
        Session asMember = switchTo(invitee, teamWs);
        mvc.perform(get("/api/v1/me").header("Authorization", "Bearer " + asMember.token()))
                .andExpect(jsonPath("$.workspace.id").value(teamWs))
                .andExpect(jsonPath("$.role").value("MEMBER"));
        mvc.perform(get("/api/v1/provider-connections").header("Authorization", "Bearer " + asMember.token()))
                .andExpect(status().isForbidden());
        MvcResult refreshed = refresh(asMember.refresh());
        assertThat(refreshed.getResponse().getStatus()).isEqualTo(200);
        assertThat(json.readTree(refreshed.getResponse().getContentAsString())
                        .get("workspace")
                        .get("id")
                        .asString())
                .isEqualTo(teamWs);
        Cookie memberCookie = refreshed.getResponse().getCookie("refresh_token");
        mvc.perform(post("/api/v1/auth/switch-workspace")
                        .header("Authorization", "Bearer " + asMember.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("workspaceId", UUID.randomUUID()))))
                .andExpect(status().isNotFound());

        // --- quy tắc vai trò
        String inviteeId = userIdOf(invitee);
        String ownerId = userIdOf(owner);
        putRole(owner, ownerId, "MEMBER", 400); // không tự đổi
        putRole(owner, inviteeId, "OWNER", 400); // OWNER không gán được
        putRole(owner, inviteeId, "ADMIN", 204);
        // Đổi vai trò ⇒ phiên ở workspace đó bị thu hồi, phải đăng nhập lại.
        assertThat(refresh(memberCookie).getResponse().getStatus()).isEqualTo(401);

        Session invitee2 = login(email.toLowerCase());
        Session asAdmin = switchTo(invitee2, teamWs);
        mvc.perform(get("/api/v1/workspace/members").header("Authorization", "Bearer " + asAdmin.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));
        postJson(asAdmin, "/api/v1/workspace/invitations", Map.of("email", "x@example.com", "role", "ADMIN"), 403);
        postJson(asAdmin, "/api/v1/workspace/invitations", Map.of("email", "x@example.com", "role", "MEMBER"), 201);
        putRole(asAdmin, ownerId, "MEMBER", 403); // ADMIN không đổi vai trò
        mvc.perform(delete("/api/v1/workspace/members/{id}", ownerId)
                        .header("Authorization", "Bearer " + asAdmin.token()))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("owner_immutable"));

        // --- xoá thành viên ⇒ mất workspace, refresh về workspace cá nhân
        mvc.perform(delete("/api/v1/workspace/members/{id}", inviteeId)
                        .header("Authorization", "Bearer " + owner.token()))
                .andExpect(status().isNoContent());
        assertThat(listSize(invitee2, "/api/v1/workspaces")).isEqualTo(1);
        assertThat(refresh(asAdmin.refresh()).getResponse().getStatus()).isEqualTo(401);
        mvc.perform(post("/api/v1/auth/switch-workspace")
                        .header("Authorization", "Bearer " + invitee2.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("workspaceId", teamWs))))
                .andExpect(status().isNotFound());

        // --- link cũ không dùng lại được sau khi đã rời workspace
        mvc.perform(post("/api/v1/invitations/accept")
                        .header("Authorization", "Bearer " + invitee2.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("token", token))))
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.code").value("invitation_used"));

        // --- thu hồi lời mời
        String pending = json.readTree(postJson(
                        owner,
                        "/api/v1/workspace/invitations",
                        Map.of("email", "later@example.com", "role", "MEMBER"),
                        201))
                .get("invitation")
                .get("id")
                .asString();
        mvc.perform(delete("/api/v1/workspace/invitations/{id}", pending)
                        .header("Authorization", "Bearer " + owner.token()))
                .andExpect(status().isNoContent());
    }

    private Session login(String email) throws Exception {
        MvcResult result = mvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("email", email, "password", "password-123"))))
                .andExpect(status().isOk())
                .andReturn();
        return new Session(read(result, "accessToken"), result.getResponse().getCookie("refresh_token"));
    }

    private void putRole(Session actor, String userId, String role, int expected) throws Exception {
        mvc.perform(put("/api/v1/workspace/members/{id}", userId)
                        .header("Authorization", "Bearer " + actor.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("role", role))))
                .andExpect(status().is(expected));
    }
}
