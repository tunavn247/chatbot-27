package com.tuna.chatbot.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tuna.chatbot.platform.conversation.ConversationService;
import com.tuna.chatbot.platform.conversation.domain.Conversation;
import com.tuna.chatbot.platform.conversation.domain.Message;
import com.tuna.chatbot.platform.conversation.internal.ConversationRepository;
import com.tuna.chatbot.platform.conversation.internal.MessageRepository;
import com.tuna.chatbot.platform.shared.security.JwtTokenService;
import com.tuna.chatbot.platform.workspace.domain.WorkspaceMember;
import com.tuna.chatbot.platform.workspace.domain.WorkspaceRole;
import com.tuna.chatbot.platform.workspace.internal.WorkspaceMemberRepository;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;

/** CF-14: đổi tên, tìm kiếm và xuất hội thoại — chỉ chủ hội thoại (cùng workspace + cùng user). */
class ConversationManagementIntegrationTest extends IntegrationTestSupport {

    private static final String TRACE_SECRET = "TRACE-SECRET-" + UUID.randomUUID();

    /** Mỗi test một IP riêng — không đụng hạn mức /auth (CF-40) dùng chung Redis với các lớp test khác. */
    private final String ip = "10.14." + (int) (Math.random() * 250) + "." + (int) (Math.random() * 250);

    @Autowired
    ConversationRepository conversations;

    @Autowired
    MessageRepository messages;

    @Autowired
    ConversationService conversationService;

    @Autowired
    JwtTokenService tokens;

    @Autowired
    WorkspaceMemberRepository members;

    /** Người dùng đã đăng nhập + một trợ lý trong workspace của họ. */
    record Actor(Session session, UUID workspaceId, UUID userId, String email, UUID assistantId) {}

    private Actor owner;
    private Actor stranger; // workspace khác
    private Actor colleague; // cùng workspace với owner, user khác

    @BeforeEach
    void setUp() throws Exception {
        owner = withAssistant(signUp("owner-" + UUID.randomUUID() + "@example.com"), "Trợ lý nhân sự");
        stranger = withAssistant(signUp("stranger-" + UUID.randomUUID() + "@example.com"), "Trợ lý khác");
        colleague = joinOwnerWorkspace();
    }

    // ------------------------------------------------------------------ rename

    @Test
    void renameNormalizesTitleKeepsActivityOrderAndIsOwnerOnly() throws Exception {
        UUID id = seed(owner, "Nghỉ phép mấy ngày?").getId();
        JsonNode before = only(list(owner, ""));

        JsonNode renamed = json.readTree(rename(owner, id, "  Chính sách \n nghỉ   phép  ")
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8));
        assertThat(renamed.get("title").asString()).isEqualTo("Chính sách nghỉ phép");
        assertThat(renamed.get("updatedAt").asString())
                .isEqualTo(before.get("updatedAt").asString());

        JsonNode after = only(list(owner, ""));
        assertThat(after.get("title").asString()).isEqualTo("Chính sách nghỉ phép");
        assertThat(after.get("updatedAt").asString())
                .as("đổi tên không đẩy hội thoại lên đầu danh sách")
                .isEqualTo(before.get("updatedAt").asString());

        rename(owner, id, "   ")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_title"));
        rename(owner, id, "x".repeat(201))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_title"));
        rename(owner, id, "y".repeat(200)).andExpect(status().isOk());
        mvc.perform(patch("/api/v1/conversations/{id}", id)
                        .header("Authorization", "Bearer " + owner.session().token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("validation_failed"));

        rename(stranger, id, "Chiếm quyền").andExpect(status().isNotFound());
        rename(colleague, id, "Chiếm quyền").andExpect(status().isNotFound());
        rename(owner, UUID.randomUUID(), "Không tồn tại").andExpect(status().isNotFound());
        assertThat(conversations.findById(id).orElseThrow().getTitle()).isEqualTo("y".repeat(200));
    }

    @Test
    void generatedTitleNeverOverridesUserTitle() throws Exception {
        UUID untouched = seed(owner, "Câu hỏi A").getId();
        UUID renamed = seed(owner, "Câu hỏi B").getId();

        assertThat(conversationService.replaceDefaultTitle(untouched, "Câu hỏi A", "Tiêu đề LLM A"))
                .isTrue();

        // Người dùng đổi tên trước khi tiêu đề LLM (chạy nền) kịp ghi.
        rename(owner, renamed, "Tên tôi đặt").andExpect(status().isOk());
        assertThat(conversationService.replaceDefaultTitle(renamed, "Câu hỏi B", "Tiêu đề LLM B"))
                .isFalse();

        assertThat(conversations.findById(untouched).orElseThrow().getTitle()).isEqualTo("Tiêu đề LLM A");
        assertThat(conversations.findById(renamed).orElseThrow().getTitle()).isEqualTo("Tên tôi đặt");
    }

    // ------------------------------------------------------------------ search

    @Test
    void searchMatchesTitleOrMessageContentCaseInsensitively() throws Exception {
        Conversation leave = seed(owner, "Quy chế NGHỈ PHÉP");
        Conversation salary = seed(owner, "Câu hỏi khác");
        messages.save(Message.user(salary.getId(), owner.workspaceId(), "Lương THÁNG 13 trả khi nào?"));
        seed(owner, "Không liên quan");

        assertThat(ids(list(owner, "nghỉ phép"))).containsExactly(leave.getId().toString());
        assertThat(ids(list(owner, "lương tháng 13")))
                .containsExactly(salary.getId().toString());
        assertThat(ids(list(owner, "không có ở đâu cả"))).isEmpty();
        assertThat(ids(list(owner, "   "))).hasSize(3); // q rỗng = không lọc
    }

    @Test
    void searchTreatsWildcardsLiterally() throws Exception {
        Conversation percent = seed(owner, "Tiến độ 100% xong_1");
        seed(owner, "Tiến độ 1000 xongA1");
        Conversation backslash = seed(owner, "Thư mục C:\\temp");

        assertThat(ids(list(owner, "100%"))).containsExactly(percent.getId().toString());
        assertThat(ids(list(owner, "xong_1"))).containsExactly(percent.getId().toString());
        assertThat(ids(list(owner, "C:\\t"))).containsExactly(backslash.getId().toString());
        assertThat(ids(list(owner, "%"))).containsExactly(percent.getId().toString());
        assertThat(ids(list(owner, "_"))).containsExactly(percent.getId().toString());
    }

    @Test
    void searchIsScopedToOwnerAndAssistant() throws Exception {
        Conversation mine = seed(owner, "Nghỉ phép năm");
        UUID otherAssistant = createAssistant(owner.session(), "Trợ lý kế toán");
        Conversation mineOtherAssistant = conversations.save(
                new Conversation(owner.workspaceId(), otherAssistant, owner.userId(), "Nghỉ phép không lương"));
        seed(colleague, "Nghỉ phép của đồng nghiệp");
        seed(stranger, "Nghỉ phép của người lạ");

        assertThat(ids(list(owner, "nghỉ phép")))
                .containsExactlyInAnyOrder(
                        mine.getId().toString(), mineOtherAssistant.getId().toString());
        String scoped = list(owner, "nghỉ phép", owner.assistantId());
        assertThat(ids(scoped)).containsExactly(mine.getId().toString());
        assertThat(ids(list(colleague, "nghỉ phép")))
                .hasSize(1)
                .doesNotContain(mine.getId().toString());
        assertThat(ids(list(stranger, "nghỉ phép")))
                .hasSize(1)
                .doesNotContain(mine.getId().toString());

        mvc.perform(get("/api/v1/conversations")
                        .param("q", "x".repeat(201))
                        .header("Authorization", "Bearer " + owner.session().token()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("query_too_long"));
    }

    // ------------------------------------------------------------------ export

    @Test
    void exportsMarkdownWithCitedSourcesAndNoTrace() throws Exception {
        UUID id = seedAnswered("Nghỉ phép năm 2026").getId();

        MvcResult result = export(owner, id, null, "Asia/Ho_Chi_Minh")
                .andExpect(status().isOk())
                .andReturn();
        MediaType type = MediaType.parseMediaType(result.getResponse().getContentType());
        assertThat(type.isCompatibleWith(MediaType.parseMediaType("text/markdown")))
                .isTrue();
        assertThat(type.getCharset()).isEqualTo(StandardCharsets.UTF_8);
        assertThat(result.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                .matches("attachment; filename=\"nghi-phep-nam-2026-\\d{4}-\\d{2}-\\d{2}\\.md\"; "
                        + "filename\\*=UTF-8''Ngh%E1%BB%89%20ph%C3%A9p%20n%C4%83m%202026-\\d{4}-\\d{2}-\\d{2}\\.md");

        String md = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(md)
                .startsWith("# Nghỉ phép năm 2026\n")
                .contains("- Trợ lý: Trợ lý nhân sự")
                .contains("- Múi giờ: Asia/Ho_Chi_Minh")
                .contains("### Người dùng · ")
                .contains("Được nghỉ phép mấy ngày?")
                .contains("### Trợ lý · ")
                .contains("Bạn được nghỉ 12 ngày [1].")
                .contains("- [1] Quy chế.pdf, trang 3 — Điều 5")
                .doesNotContain("Phụ lục.docx") // nguồn không được trích dẫn
                .doesNotContain(TRACE_SECRET);
    }

    @Test
    void exportsJsonWithoutTrace() throws Exception {
        UUID id = seedAnswered("Plain title").getId();

        MvcResult result =
                export(owner, id, "json", null).andExpect(status().isOk()).andReturn();
        assertThat(MediaType.parseMediaType(result.getResponse().getContentType())
                        .isCompatibleWith(MediaType.APPLICATION_JSON))
                .isTrue();
        assertThat(result.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION))
                .matches("attachment; filename=\"plain-title-\\d{4}-\\d{2}-\\d{2}\\.json\"");

        String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).doesNotContain(TRACE_SECRET).doesNotContainIgnoringCase("trace");
        JsonNode root = json.readTree(body);
        assertThat(root.get("version").asInt()).isEqualTo(1);
        assertThat(root.get("conversation").get("id").asString()).isEqualTo(id.toString());
        assertThat(root.get("conversation").get("assistantName").asString()).isEqualTo("Trợ lý nhân sự");
        JsonNode msgs = root.get("messages");
        assertThat(msgs).hasSize(2);
        assertThat(msgs.get(0).get("role").asString()).isEqualTo("USER");
        JsonNode answer = msgs.get(1);
        assertThat(answer.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(answer.get("model").asString()).isEqualTo("mock-chat");
        assertThat(answer.get("inputTokens").asInt()).isEqualTo(11);
        assertThat(answer.get("citations").get(0).asInt()).isEqualTo(1);
        assertThat(answer.get("sources").get(0).get("documentName").asString()).isEqualTo("Quy chế.pdf");
        assertThat(answer.get("sources")).hasSize(2);
    }

    @Test
    void exportRejectsStrangersAndBadParameters() throws Exception {
        UUID id = seedAnswered("Bí mật").getId();

        export(stranger, id, null, null).andExpect(status().isNotFound());
        export(colleague, id, "json", null).andExpect(status().isNotFound());
        export(owner, id, "pdf", null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("unsupported_format"));
        export(owner, id, "markdown", "Mars/Base")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_time_zone"));
        export(owner, id, "JSON", null).andExpect(status().isOk());
    }

    // ------------------------------------------------------------------ helpers

    private Session signUp(String email) throws Exception {
        MvcResult result = mvc.perform(post("/api/v1/auth/register")
                        .with(r -> {
                            r.setRemoteAddr(ip);
                            return r;
                        })
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(
                                Map.of("email", email, "password", "password-123", "displayName", "Tester"))))
                .andExpect(status().isCreated())
                .andReturn();
        return new Session(read(result, "accessToken"), null);
    }

    private Actor withAssistant(Session session, String assistantName) throws Exception {
        JsonNode me = json.readTree(getOk(session, "/api/v1/me"));
        UUID workspaceId = UUID.fromString(me.get("workspace").get("id").asString());
        UUID userId = UUID.fromString(me.get("user").get("id").asString());
        String email = me.get("user").get("email").asString();
        return new Actor(session, workspaceId, userId, email, createAssistant(session, assistantName));
    }

    private UUID createAssistant(Session session, String name) throws Exception {
        String provider = idOf(postJson(
                session,
                "/api/v1/provider-connections",
                Map.of("name", "Mock " + UUID.randomUUID(), "preset", "mock", "type", "MOCK"),
                201));
        return UUID.fromString(idOf(postJson(
                session,
                "/api/v1/assistants",
                Map.of("name", name, "chatConnectionId", provider, "chatModel", "mock-chat"),
                201)));
    }

    /** User thứ hai là MEMBER trong workspace của owner (token cấp thẳng như RoleAccessIntegrationTest). */
    private Actor joinOwnerWorkspace() throws Exception {
        String email = "colleague-" + UUID.randomUUID() + "@example.com";
        Session personal = signUp(email);
        UUID userId = UUID.fromString(json.readTree(getOk(personal, "/api/v1/me"))
                .get("user")
                .get("id")
                .asString());
        members.save(new WorkspaceMember(owner.workspaceId(), userId, WorkspaceRole.MEMBER));
        Session session = new Session(
                tokens.issue(userId, owner.workspaceId(), WorkspaceRole.MEMBER.name(), email)
                        .value(),
                null);
        return new Actor(session, owner.workspaceId(), userId, email, owner.assistantId());
    }

    private Conversation seed(Actor actor, String title) {
        return conversations.save(new Conversation(actor.workspaceId(), actor.assistantId(), actor.userId(), title));
    }

    /** Hội thoại 1 hỏi – 1 đáp: 2 nguồn, chỉ trích dẫn nguồn [1], kèm trace nội bộ. */
    private Conversation seedAnswered(String title) {
        Conversation conversation = seed(owner, title);
        messages.save(Message.user(conversation.getId(), owner.workspaceId(), "Được nghỉ phép mấy ngày?"));
        Message answer = Message.assistant(
                conversation.getId(),
                owner.workspaceId(),
                "Bạn được nghỉ 12 ngày [1].",
                Message.Status.COMPLETED,
                "[{\"index\":1,\"documentName\":\"Quy chế.pdf\",\"page\":3,\"heading\":\"Điều 5\",\"snippet\":\"…\"},"
                        + "{\"index\":2,\"documentName\":\"Phụ lục.docx\",\"page\":null,\"heading\":null}]",
                "[1]",
                "mock-chat",
                11,
                7,
                120,
                null);
        answer.attachTrace("{\"version\":1,\"steps\":[{\"name\":\"" + TRACE_SECRET + "\"}]}");
        messages.save(answer);
        return conversation;
    }

    private ResultActions rename(Actor actor, UUID id, String title) throws Exception {
        return mvc.perform(patch("/api/v1/conversations/{id}", id)
                .header("Authorization", "Bearer " + actor.session().token())
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("title", title))));
    }

    private ResultActions export(Actor actor, UUID id, String format, String tz) throws Exception {
        var request = get("/api/v1/conversations/{id}/export", id)
                .header("Authorization", "Bearer " + actor.session().token());
        if (format != null) {
            request.param("format", format);
        }
        if (tz != null) {
            request.param("tz", tz);
        }
        return mvc.perform(request);
    }

    private String list(Actor actor, String q) throws Exception {
        return list(actor, q, null);
    }

    private String list(Actor actor, String q, UUID assistantId) throws Exception {
        var request = get("/api/v1/conversations")
                .param("q", q)
                .header("Authorization", "Bearer " + actor.session().token());
        if (assistantId != null) {
            request.param("assistantId", assistantId.toString());
        }
        return mvc.perform(request)
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
    }

    private JsonNode only(String listJson) {
        JsonNode items = json.readTree(listJson);
        assertThat(items).hasSize(1);
        return items.get(0);
    }

    private List<String> ids(String listJson) {
        List<String> ids = new ArrayList<>();
        json.readTree(listJson).forEach(item -> ids.add(item.get("id").asString()));
        return ids;
    }
}
