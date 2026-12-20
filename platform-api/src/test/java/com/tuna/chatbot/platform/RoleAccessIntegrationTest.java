package com.tuna.chatbot.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tuna.chatbot.platform.shared.security.JwtTokenService;
import com.tuna.chatbot.platform.workspace.domain.WorkspaceMember;
import com.tuna.chatbot.platform.workspace.domain.WorkspaceRole;
import com.tuna.chatbot.platform.workspace.internal.WorkspaceMemberRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

/**
 * CF-02: MEMBER chỉ chat. Quét <b>mọi</b> endpoint {@code /api/v1/**} (như CF-46): endpoint trong {@link #MEMBER_ALLOWED}
 * không được trả 403, mọi endpoint khác phải trả 403 — endpoint mới mặc định chỉ dành cho quản trị.
 */
class RoleAccessIntegrationTest extends IntegrationTestSupport {

    /** Những gì MEMBER được gọi. Thêm vào đây = cố ý mở cho MEMBER (sửa cả SecurityConfig và 06-security.md). */
    private static final Set<String> MEMBER_ALLOWED = Set.of(
            "GET /api/v1/me",
            "GET /api/v1/workspaces",
            "POST /api/v1/invitations/preview",
            "POST /api/v1/invitations/accept",
            "GET /api/v1/assistants",
            "GET /api/v1/assistants/{id}",
            "POST /api/v1/chat/stream",
            "GET /api/v1/conversations",
            "GET /api/v1/conversations/{id}/messages",
            "DELETE /api/v1/conversations/{id}",
            "PATCH /api/v1/conversations/{id}",
            "GET /api/v1/conversations/{id}/export",
            "GET /api/v1/messages/{id}/trace",
            "POST /api/v1/messages/{id}/feedback");

    @Autowired
    JwtTokenService tokens;

    @Autowired
    WorkspaceMemberRepository members;

    private Session joinAs(Session owner, WorkspaceRole role) throws Exception {
        UUID workspaceId = UUID.fromString(json.readTree(getOk(owner, "/api/v1/me"))
                .get("workspace")
                .get("id")
                .asString());
        String email = role.name().toLowerCase() + "-" + UUID.randomUUID() + "@example.com";
        Session personal = register(email);
        UUID userId = UUID.fromString(json.readTree(getOk(personal, "/api/v1/me"))
                .get("user")
                .get("id")
                .asString());
        members.save(new WorkspaceMember(workspaceId, userId, role));
        return new Session(tokens.issue(userId, workspaceId, role.name(), email).value(), null);
    }

    @Test
    void memberCanOnlyChat() throws Exception {
        Session owner = register("owner-" + UUID.randomUUID() + "@example.com");
        Map<String, String> ids = createOwnerResources(owner);
        Session member = joinAs(owner, WorkspaceRole.MEMBER);

        List<String> wrong = new ArrayList<>();
        for (Endpoint endpoint : discoverEndpoints()) {
            String url = endpoint.pattern().contains("{") ? expand(endpoint, ids) : endpoint.pattern();
            // Body rỗng: endpoint bị chặn trả 403 trước validation; endpoint được phép trả 400/404/... (≠ 403).
            MvcResult result = mvc.perform(request(endpoint.method(), url)
                            .header("Authorization", "Bearer " + member.token())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{}"))
                    .andReturn();
            int code = result.getResponse().getStatus();
            boolean allowed = MEMBER_ALLOWED.contains(endpoint.key());
            if (allowed == (code == 403)) {
                wrong.add(endpoint.key() + " → " + code + (allowed ? " (phải được phép)" : " (phải bị chặn 403)"));
            }
            if (code == 403) {
                assertThat(result.getResponse().getContentType()).startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
                assertThat(result.getResponse().getContentAsString()).contains("\"code\":\"forbidden\"");
            }
        }
        assertThat(wrong).isEmpty();

        // Thực sự chat được với trợ lý của workspace; hội thoại là của riêng MEMBER.
        mvc.perform(get("/api/v1/assistants").header("Authorization", "Bearer " + member.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(ids.get("assistants")));
        MvcResult started = mvc.perform(post("/api/v1/chat/stream")
                        .header("Authorization", "Bearer " + member.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .content(json.writeValueAsString(
                                Map.of("assistantId", ids.get("assistants"), "message", "Câu hỏi của member"))))
                .andReturn();
        started.getAsyncResult(10_000);
        mvc.perform(asyncDispatch(started)).andExpect(status().isOk());
        assertThat(listSize(member, "/api/v1/conversations")).isEqualTo(1);
        assertThat(listSize(owner, "/api/v1/conversations")).isEqualTo(1); // không thấy hội thoại của member
        // Hội thoại của OWNER: MEMBER không đọc được (404, không phải 403 — không lộ tồn tại).
        mvc.perform(get("/api/v1/conversations/{id}/messages", ids.get("conversations"))
                        .header("Authorization", "Bearer " + member.token()))
                .andExpect(status().isNotFound());
    }

    @Test
    void adminManagesEverything() throws Exception {
        Session owner = register("owner-" + UUID.randomUUID() + "@example.com");
        Map<String, String> ids = createOwnerResources(owner);
        Session admin = joinAs(owner, WorkspaceRole.ADMIN);

        mvc.perform(get("/api/v1/provider-connections").header("Authorization", "Bearer " + admin.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(ids.get("provider-connections")));
        mvc.perform(request(
                                org.springframework.http.HttpMethod.PUT,
                                "/api/v1/knowledge-bases/" + ids.get("knowledge-bases"))
                        .header("Authorization", "Bearer " + admin.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Đổi bởi admin\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Đổi bởi admin"));
    }
}
