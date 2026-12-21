package com.tuna.chatbot.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tuna.chatbot.platform.engine.EngineContracts.SseEvent;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * CF-61: widget nhúng web — khoá công khai + origin (CORS theo widget), phiên khách ẩn danh, hội thoại thuộc khách,
 * usage "Widget · <tên>", nhật ký, rate limit theo khách.
 */
class WidgetIntegrationTest extends IntegrationTestSupport {

    private static final String SITE = "https://shop.example.com";
    private static final Pattern KEY = Pattern.compile("^tcbw_[a-z0-9]{24}$");
    private static final Pattern VISITOR = Pattern.compile("^tcbv_[A-Za-z0-9_-]{43}$");
    private static final Pattern CONVERSATION_ID = Pattern.compile("\"conversationId\":\"([0-9a-f-]{36})\"");

    @Autowired
    JdbcTemplate jdbc;

    record Workspace(Session owner, String assistant, String otherAssistant) {}

    @BeforeEach
    void engineAnswers() {
        doAnswer(inv -> {
                    Predicate<SseEvent> listener = inv.getArgument(1);
                    listener.test(new SseEvent("token", "{\"delta\":\"Chào\"}"));
                    listener.test(new SseEvent(
                            "done",
                            "{\"status\":\"COMPLETED\",\"answer\":\"Chào bạn\",\"citations\":[],"
                                    + "\"usage\":{\"model\":\"mock-chat\",\"inputTokens\":30,\"outputTokens\":2},"
                                    + "\"latencyMs\":5}"));
                    return null;
                })
                .when(engine)
                .streamChat(any(), any());
    }

    @Test
    void embeddedWidgetChatsFromAllowedOriginsOnly() throws Exception {
        Workspace ws = workspace("widget");
        JsonNode widget = json.readTree(postJson(
                ws.owner(),
                "/api/v1/widgets",
                Map.of(
                        "name",
                        "Website bán hàng",
                        "assistantId",
                        ws.assistant(),
                        "allowedOrigins",
                        List.of("HTTPS://Shop.Example.com:443/", "http://localhost:8089"),
                        "welcomeMessage",
                        "Xin chào!",
                        "color",
                        "#0F766E"),
                201));
        String key = widget.get("publicKey").asString();
        assertThat(key).matches(KEY);
        assertThat(widget.get("allowedOrigins").toString())
                .isEqualTo("[\"https://shop.example.com\",\"http://localhost:8089\"]");
        assertThat(widget.get("color").asString()).isEqualTo("#0f766e");
        String base = "/api/public/v1/widgets/" + key;

        // Preflight: đúng origin ⇒ 204 + CORS; origin lạ ⇒ 403, không CORS.
        mvc.perform(options(base + "/chat")
                        .header("Origin", SITE)
                        .header("Access-Control-Request-Method", "POST")
                        .header("Access-Control-Request-Headers", "authorization,content-type"))
                .andExpect(status().isNoContent())
                .andExpect(header().string("Access-Control-Allow-Origin", SITE))
                .andExpect(header().string("Access-Control-Allow-Headers", "Authorization, Content-Type"))
                .andExpect(header().doesNotExist("Access-Control-Allow-Credentials"));
        mvc.perform(options(base + "/chat")
                        .header("Origin", "https://evil.example.com")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isForbidden())
                .andExpect(header().doesNotExist("Access-Control-Allow-Origin"));
        mvc.perform(get(base + "/config").header("Origin", "https://shop.example.com.evil.com"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("origin_not_allowed"));
        mvc.perform(get(base + "/config")).andExpect(status().isForbidden());
        mvc.perform(get("/api/public/v1/widgets/tcbw_" + "a".repeat(24) + "/config")
                        .header("Origin", SITE))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("widget_not_found"));

        // Cấu hình công khai: tiêu đề mặc định = tên trợ lý.
        mvc.perform(get(base + "/config").header("Origin", SITE))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", SITE))
                .andExpect(jsonPath("$.title").value("Trợ lý"))
                .andExpect(jsonPath("$.welcomeMessage").value("Xin chào!"))
                .andExpect(jsonPath("$.color").value("#0f766e"));

        // Phiên khách + chat + hỏi tiếp.
        String visitor = session(base, SITE);
        assertThat(visitor).matches(VISITOR);
        assertThat(jdbc.queryForObject(
                        "SELECT count(*) FROM widget_visitors WHERE token_hash = ?", Long.class, visitor))
                .isZero();
        MockHttpServletResponse first = chat(base, SITE, visitor, null, "Giờ mở cửa?");
        assertThat(first.getStatus()).isEqualTo(200);
        assertThat(first.getHeader("Access-Control-Allow-Origin")).isEqualTo(SITE);
        String conversation = conversationId(first);
        assertThat(chat(base, SITE, visitor, conversation, "Còn thứ bảy?").getStatus())
                .isEqualTo(200);
        mvc.perform(get(base + "/conversations/" + conversation + "/messages")
                        .header("Origin", SITE)
                        .header("Authorization", "Bearer " + visitor))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(4))
                .andExpect(jsonPath("$[0].content").value("Giờ mở cửa?"))
                .andExpect(jsonPath("$[1].content").value("Chào bạn"));
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT user_id, api_key_id, widget_id, widget_visitor_id FROM conversations WHERE id = ?::uuid",
                conversation);
        assertThat(row.get("user_id")).isNull();
        assertThat(row.get("api_key_id")).isNull();
        assertThat(row.get("widget_id").toString()).isEqualTo(widget.get("id").asString());

        // Khách khác, widget khác, người dùng: không mở được hội thoại này.
        String stranger = session(base, SITE);
        assertThat(chat(base, SITE, stranger, conversation, "xem trộm").getStatus())
                .isEqualTo(404);
        mvc.perform(get(base + "/conversations/" + conversation + "/messages")
                        .header("Origin", SITE)
                        .header("Authorization", "Bearer " + stranger))
                .andExpect(status().isNotFound());
        JsonNode sibling = json.readTree(postJson(
                ws.owner(),
                "/api/v1/widgets",
                Map.of("name", "Trang khác", "assistantId", ws.otherAssistant(), "allowedOrigins", List.of(SITE)),
                201));
        String siblingBase =
                "/api/public/v1/widgets/" + sibling.get("publicKey").asString();
        assertThat(chat(siblingBase, SITE, visitor, null, "token sai widget").getStatus())
                .isEqualTo(401);
        mvc.perform(get("/api/v1/conversations/" + conversation + "/messages")
                        .header("Authorization", "Bearer " + ws.owner().token()))
                .andExpect(status().isNotFound());
        assertThat(getOk(ws.owner(), "/api/v1/conversations")).doesNotContain(conversation);

        // Token khách không dùng được ở API khác; thiếu / sai token ⇒ 401.
        mvc.perform(get("/api/v1/me").header("Authorization", "Bearer " + visitor))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/public/v1/assistant").header("Authorization", "Bearer " + visitor))
                .andExpect(status().isUnauthorized());
        for (String token : new String[] {null, "tcbv_nope", visitor + "x"}) {
            assertThat(chat(base, SITE, token, null, "hi").getStatus()).isEqualTo(401);
        }

        // Usage gộp theo widget.
        String today = LocalDate.now(ZoneOffset.UTC).toString();
        assertThat(getOk(ws.owner(), "/api/v1/usage/breakdown?by=user&from=" + today + "&to=" + today))
                .contains("Widget · Website bán hàng");

        // Đổi origin có hiệu lực ngay; tắt ⇒ 404 và không sửa được nữa.
        Map<String, Object> body = new HashMap<>();
        body.put("name", "Website bán hàng");
        body.put("assistantId", ws.assistant());
        body.put("allowedOrigins", List.of("https://new.example.com"));
        mvc.perform(put("/api/v1/widgets/" + widget.get("id").asString())
                        .header("Authorization", "Bearer " + ws.owner().token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.allowedOrigins[0]").value("https://new.example.com"));
        mvc.perform(get(base + "/config").header("Origin", SITE)).andExpect(status().isForbidden());
        mvc.perform(get(base + "/config").header("Origin", "https://new.example.com"))
                .andExpect(status().isOk());
        for (int i = 0; i < 2; i++) {
            mvc.perform(delete("/api/v1/widgets/" + widget.get("id").asString())
                            .header("Authorization", "Bearer " + ws.owner().token()))
                    .andExpect(status().isNoContent());
        }
        mvc.perform(get(base + "/config").header("Origin", "https://new.example.com"))
                .andExpect(status().isNotFound());
        mvc.perform(put("/api/v1/widgets/" + widget.get("id").asString())
                        .header("Authorization", "Bearer " + ws.owner().token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("widget_disabled"));

        JsonNode list = json.readTree(getOk(ws.owner(), "/api/v1/widgets"));
        assertThat(list.get(0).get("id").asString()).isEqualTo(sibling.get("id").asString());
        assertThat(list.get(1).get("disabledAt").isNull()).isFalse();
        String audit = getOk(ws.owner(), "/api/v1/audit-events?category=widget");
        assertThat(audit).contains("widget.created").contains("widget.updated").contains("widget.disabled");
        assertThat(audit).doesNotContain(visitor);
    }

    @Test
    void validatesInputAndLimitsVisitors() throws Exception {
        Workspace ws = workspace("widget-limits");
        for (Object origins : new Object[] {
            List.of("https://ok.example.com/path"),
            List.of("ftp://files.example.com"),
            List.of("https://*.example.com"),
            List.of("https://user@example.com"),
            List.of("   ")
        }) {
            mvc.perform(post("/api/v1/widgets")
                            .header("Authorization", "Bearer " + ws.owner().token())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(json.writeValueAsString(
                                    Map.of("name", "X", "assistantId", ws.assistant(), "allowedOrigins", origins))))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value("invalid_origin"));
        }
        mvc.perform(post("/api/v1/widgets")
                        .header("Authorization", "Bearer " + ws.owner().token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "name",
                                "X",
                                "assistantId",
                                ws.assistant(),
                                "allowedOrigins",
                                List.of(SITE),
                                "color",
                                "red"))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_color"));
        // Trợ lý của workspace khác ⇒ 404.
        Workspace other = workspace("widget-other");
        mvc.perform(post("/api/v1/widgets")
                        .header("Authorization", "Bearer " + ws.owner().token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "name", "X", "assistantId", other.assistant(), "allowedOrigins", List.of(SITE)))))
                .andExpect(status().isNotFound());

        // Rate limit chat theo khách (ngưỡng chat mặc định 20/phút); 429 vẫn có CORS để widget đọc được.
        String key = json.readTree(postJson(
                        ws.owner(),
                        "/api/v1/widgets",
                        Map.of("name", "Limit", "assistantId", ws.assistant(), "allowedOrigins", List.of(SITE)),
                        201))
                .get("publicKey")
                .asString();
        String base = "/api/public/v1/widgets/" + key;
        String visitor = session(base, SITE);
        for (int i = 0; i < 20; i++) {
            assertThat(chat(base, SITE, visitor, null, "câu " + i).getStatus()).isEqualTo(200);
        }
        MockHttpServletResponse limited = chat(base, SITE, visitor, null, "quá nhanh");
        assertThat(limited.getStatus()).isEqualTo(429);
        assertThat(limited.getHeader("Retry-After")).isNotBlank();
        assertThat(limited.getHeader("Access-Control-Allow-Origin")).isEqualTo(SITE);
        // Khách khác vẫn chat được.
        assertThat(chat(base, SITE, session(base, SITE), null, "tôi là khách khác")
                        .getStatus())
                .isEqualTo(200);
    }

    // ---------------------------------------------------------------------------------------------------------------

    private Workspace workspace(String prefix) throws Exception {
        Session owner = register(prefix + "-" + UUID.randomUUID() + "@example.com");
        String provider = idOf(postJson(
                owner, "/api/v1/provider-connections", Map.of("name", "Mock", "preset", "mock", "type", "MOCK"), 201));
        String assistant = idOf(postJson(
                owner,
                "/api/v1/assistants",
                Map.of("name", "Trợ lý", "chatConnectionId", provider, "chatModel", "mock-chat"),
                201));
        String other = idOf(postJson(
                owner,
                "/api/v1/assistants",
                Map.of("name", "Trợ lý 2", "chatConnectionId", provider, "chatModel", "mock-chat"),
                201));
        return new Workspace(owner, assistant, other);
    }

    private String session(String base, String origin) throws Exception {
        String body = mvc.perform(post(base + "/sessions").header("Origin", origin))
                .andExpect(status().isCreated())
                .andExpect(header().string("Access-Control-Allow-Origin", origin))
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        return json.readTree(body).get("visitorToken").asString();
    }

    private MockHttpServletResponse chat(
            String base, String origin, String visitor, String conversationId, String message) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("message", message);
        if (conversationId != null) {
            body.put("conversationId", conversationId);
        }
        var request = post(base + "/chat")
                .header("Origin", origin)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.TEXT_EVENT_STREAM)
                .content(json.writeValueAsString(body));
        if (visitor != null) {
            request = request.header("Authorization", "Bearer " + visitor);
        }
        MvcResult started = mvc.perform(request).andReturn();
        if (!started.getRequest().isAsyncStarted()) {
            return started.getResponse();
        }
        started.getAsyncResult(10_000);
        return mvc.perform(asyncDispatch(started)).andReturn().getResponse();
    }

    private static String conversationId(MockHttpServletResponse response) throws Exception {
        Matcher matcher = CONVERSATION_ID.matcher(response.getContentAsString(StandardCharsets.UTF_8));
        assertThat(matcher.find()).isTrue();
        return matcher.group(1);
    }
}
