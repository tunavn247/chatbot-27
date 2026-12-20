package com.tuna.chatbot.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tuna.chatbot.platform.engine.EngineContracts.SseEvent;
import com.tuna.chatbot.platform.shared.id.Ids;
import com.tuna.chatbot.platform.shared.security.JwtTokenService;
import com.tuna.chatbot.platform.workspace.domain.WorkspaceMember;
import com.tuna.chatbot.platform.workspace.domain.WorkspaceRole;
import com.tuna.chatbot.platform.workspace.internal.WorkspaceMemberRepository;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MvcResult;
import tools.jackson.databind.JsonNode;

/**
 * CF-15: dashboard usage & chi phí. Dữ liệu seed bằng SQL với {@code created_at} cố định (năm 2020 — luôn nằm ngoài kỳ
 * mặc định 30 ngày) trên hai workspace; một lượt chat thật qua engine mock kiểm tra đường ghi usage → dashboard.
 */
class UsageIntegrationTest extends IntegrationTestSupport {

    private static final String VN = "Asia/Ho_Chi_Minh";
    private static final String RANGE = "from=2020-03-01&to=2020-03-03";

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    JwtTokenService tokens;

    @Autowired
    WorkspaceMemberRepository members;

    record Workspace(Session owner, UUID id, UUID ownerId, String ownerEmail, String provider) {}

    @Test
    void aggregatesUsageAndCostsPerWorkspace() throws Exception {
        Workspace a = workspace("usage-a");
        UUID a1 = UUID.fromString(assistant(a, "Trợ lý A1"));
        UUID a2 = UUID.fromString(assistant(a, "Trợ lý A2"));
        String memberEmail = "usage-member-" + UUID.randomUUID() + "@example.com";
        Session memberPersonal = register(memberEmail);
        UUID memberId = UUID.fromString(json.readTree(getOk(memberPersonal, "/api/v1/me"))
                .get("user")
                .get("id")
                .asString());
        members.save(new WorkspaceMember(a.id(), memberId, WorkspaceRole.MEMBER));
        Session member = new Session(
                tokens.issue(memberId, a.id(), "MEMBER", memberEmail).value(), null);

        UUID conv1 = conversation(a.id(), a1, a.ownerId());
        UUID conv2 = conversation(a.id(), a2, memberId);
        // 23:30 và 00:30 giờ VN: cùng ngày UTC (01/03) nhưng khác ngày ở VN.
        message(conv1, a.id(), "ASSISTANT", "2020-03-01T16:30:00Z", "gpt-x", 1_000, 500);
        message(conv1, a.id(), "ASSISTANT", "2020-03-01T17:30:00Z", "gpt-x", 2_000, 1_000);
        message(conv1, a.id(), "ASSISTANT", "2020-03-02T03:00:00Z", "cheap-y", 1_000_000, 0);
        message(conv2, a.id(), "ASSISTANT", "2020-03-02T05:00:00Z", "unpriced-z", 300, 200);
        message(conv2, a.id(), "ASSISTANT", "2020-03-02T06:00:00Z", null, null, null); // lỗi trước khi gọi model
        message(conv2, a.id(), "USER", "2020-03-02T05:00:00Z", null, 50_000, null); // không phải câu trả lời
        message(conv1, a.id(), "ASSISTANT", "2020-02-28T00:00:00Z", "gpt-x", 999, 999); // ngoài khoảng

        Workspace b = workspace("usage-b");
        UUID b1 = UUID.fromString(assistant(b, "Trợ lý B"));
        message(
                conversation(b.id(), b1, b.ownerId()),
                b.id(),
                "ASSISTANT",
                "2020-03-01T18:00:00Z",
                "gpt-x",
                777_777,
                777_777);

        putPrice(b, "gpt-x", "999", "999", null, 200);
        putPrice(a, "gpt-x", "2.5", "10", null, 200);
        putPrice(a, "cheap-y", "2500", "0", "VND", 200);

        // --- Tổng: 5 câu trả lời trong [01/03, 03/03] giờ VN; giá của B không ảnh hưởng A
        JsonNode summary = fetch(a.owner(), "/api/v1/usage/summary?" + RANGE + "&tz=" + VN);
        assertThat(summary.get("from").asString()).isEqualTo("2020-03-01");
        assertThat(summary.get("timeZone").asString()).isEqualTo(VN);
        assertThat(summary.get("assistantMessages").asLong()).isEqualTo(5);
        assertThat(summary.get("inputTokens").asLong()).isEqualTo(1_003_300);
        assertThat(summary.get("outputTokens").asLong()).isEqualTo(1_700);
        assertCosts(summary.get("costs"), Map.of("USD", "0.0225", "VND", "2500"));
        assertThat(strings(summary.get("unpricedModels"))).containsExactly("unpriced-z");

        // --- Theo ngày: chia theo giờ VN, đủ mọi ngày
        JsonNode daily =
                fetch(a.owner(), "/api/v1/usage/daily?" + RANGE + "&tz=" + VN).get("days");
        assertThat(daily).hasSize(3);
        assertThat(daily.get(0).get("date").asString()).isEqualTo("2020-03-01");
        assertThat(daily.get(0).get("assistantMessages").asLong()).isEqualTo(1);
        assertThat(daily.get(0).get("inputTokens").asLong()).isEqualTo(1_000);
        assertCosts(daily.get(0).get("costs"), Map.of("USD", "0.0075"));
        assertThat(daily.get(1).get("assistantMessages").asLong()).isEqualTo(4);
        assertThat(daily.get(1).get("inputTokens").asLong()).isEqualTo(1_002_300);
        assertCosts(daily.get(1).get("costs"), Map.of("USD", "0.015", "VND", "2500"));
        assertThat(daily.get(2).get("date").asString()).isEqualTo("2020-03-03");
        assertThat(daily.get(2).get("assistantMessages").asLong()).isZero();
        assertThat(daily.get(2).get("costs")).isEmpty();

        JsonNode dailyUtc = fetch(a.owner(), "/api/v1/usage/daily?" + RANGE).get("days");
        assertThat(dailyUtc.get(0).get("assistantMessages").asLong()).isEqualTo(2);
        assertThat(dailyUtc.get(1).get("assistantMessages").asLong()).isEqualTo(3);

        // Ranh giới ngày: 02/03 giờ VN gồm tin 00:30 VN (= 17:30 UTC ngày 01/03)
        assertThat(fetch(a.owner(), "/api/v1/usage/summary?from=2020-03-02&to=2020-03-02&tz=" + VN)
                        .get("assistantMessages")
                        .asLong())
                .isEqualTo(4);
        assertThat(fetch(a.owner(), "/api/v1/usage/summary?from=2020-03-02&to=2020-03-02")
                        .get("assistantMessages")
                        .asLong())
                .isEqualTo(3);

        // --- Phân tích theo model / trợ lý / thành viên
        JsonNode byModel = fetch(a.owner(), "/api/v1/usage/breakdown?by=model&" + RANGE + "&tz=" + VN);
        assertThat(byModel.get("by").asString()).isEqualTo("model");
        JsonNode items = byModel.get("items");
        assertThat(keys(items)).containsExactly("cheap-y", "gpt-x", "unpriced-z", "(không rõ)");
        assertCosts(items.get(1).get("costs"), Map.of("USD", "0.0225"));
        assertThat(items.get(1).get("assistantMessages").asLong()).isEqualTo(2);
        assertThat(items.get(2).get("costs")).isEmpty();
        assertThat(strings(items.get(2).get("unpricedModels"))).containsExactly("unpriced-z");
        assertThat(items.get(3).get("unpricedModels")).isEmpty();

        JsonNode byAssistant = fetch(a.owner(), "/api/v1/usage/breakdown?by=assistant&" + RANGE + "&tz=" + VN)
                .get("items");
        assertThat(keys(byAssistant)).containsExactly(a1.toString(), a2.toString());
        assertThat(byAssistant.get(0).get("label").asString()).isEqualTo("Trợ lý A1");
        assertThat(byAssistant.get(0).get("assistantMessages").asLong()).isEqualTo(3);
        assertCosts(byAssistant.get(0).get("costs"), Map.of("USD", "0.0225", "VND", "2500"));
        assertThat(byAssistant.get(1).get("assistantMessages").asLong()).isEqualTo(2);

        JsonNode byUser = fetch(a.owner(), "/api/v1/usage/breakdown?by=user&" + RANGE + "&tz=" + VN)
                .get("items");
        assertThat(keys(byUser)).containsExactly(a.ownerId().toString(), memberId.toString());
        assertThat(byUser.get(0).get("detail").asString()).isEqualTo(a.ownerEmail());
        assertThat(byUser.get(1).get("label").asString()).isEqualTo("Tester");

        assertThat(fetch(a.owner(), "/api/v1/usage/breakdown?limit=1&" + RANGE).get("items"))
                .hasSize(1);

        // --- Cô lập: B chỉ thấy dữ liệu của B
        JsonNode bSummary = fetch(b.owner(), "/api/v1/usage/summary?" + RANGE + "&tz=" + VN);
        assertThat(bSummary.get("assistantMessages").asLong()).isEqualTo(1);
        assertThat(bSummary.get("inputTokens").asLong()).isEqualTo(777_777);
        String bModels = getOk(b.owner(), "/api/v1/usage/breakdown?by=assistant&" + RANGE);
        assertThat(bModels).doesNotContain(a1.toString()).doesNotContain("Trợ lý A1");
        JsonNode bPrices = fetch(b.owner(), "/api/v1/usage/prices");
        assertThat(bPrices).hasSize(1);
        assertThat(bPrices.get(0).get("inputPerMtok").decimalValue()).isEqualByComparingTo("999");

        // --- MEMBER không xem được
        mvc.perform(get("/api/v1/usage/summary").header("Authorization", "Bearer " + member.token()))
                .andExpect(status().isForbidden());
        mvc.perform(put("/api/v1/usage/prices")
                        .header("Authorization", "Bearer " + member.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"model\":\"gpt-x\",\"inputPerMtok\":0,\"outputPerMtok\":0}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void chatTurnIsRecordedAndPricedInTheDefaultPeriod() throws Exception {
        Workspace ws = workspace("usage-chat");
        String assistant = assistant(ws, "Trợ lý chat");
        putPrice(ws, "gpt-live", "2.5", "10", "USD", 200);
        doAnswer(inv -> {
                    Predicate<SseEvent> listener = inv.getArgument(1);
                    listener.test(new SseEvent(
                            "done",
                            "{\"status\":\"COMPLETED\",\"answer\":\"Chào\",\"citations\":[],"
                                    + "\"usage\":{\"model\":\"gpt-live\",\"inputTokens\":40,\"outputTokens\":2},"
                                    + "\"latencyMs\":5}"));
                    return null;
                })
                .when(engine)
                .streamChat(any(), any());
        MvcResult started = mvc.perform(post("/api/v1/chat/stream")
                        .header("Authorization", "Bearer " + ws.owner().token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .content(json.writeValueAsString(Map.of("assistantId", assistant, "message", "Xin chào"))))
                .andReturn();
        started.getAsyncResult(10_000);
        mvc.perform(asyncDispatch(started)).andExpect(status().isOk());

        JsonNode summary = fetch(ws.owner(), "/api/v1/usage/summary"); // mặc định: 30 ngày gần nhất, UTC
        assertThat(summary.get("timeZone").asString()).isEqualTo("UTC");
        assertThat(summary.get("assistantMessages").asLong()).isEqualTo(1);
        assertThat(summary.get("inputTokens").asLong()).isEqualTo(40);
        assertThat(summary.get("outputTokens").asLong()).isEqualTo(2);
        assertCosts(summary.get("costs"), Map.of("USD", "0.00012"));
        assertThat(fetch(ws.owner(), "/api/v1/usage/daily").get("days")).hasSize(30);
    }

    @Test
    void rejectsInvalidQueries() throws Exception {
        Workspace ws = workspace("usage-invalid");
        expectError(ws, "/api/v1/usage/summary?tz=Mars/Base", "invalid_time_zone");
        expectError(ws, "/api/v1/usage/daily?tz=%2B07:00", "invalid_time_zone");
        expectError(ws, "/api/v1/usage/summary?from=2020-03-02&to=2020-03-01", "invalid_range");
        expectError(ws, "/api/v1/usage/daily?from=2019-01-01&to=2020-03-01", "range_too_long");
        expectError(ws, "/api/v1/usage/summary?from=01-03-2020", "malformed_request");
        expectError(ws, "/api/v1/usage/breakdown?by=provider", "invalid_breakdown");
        expectError(ws, "/api/v1/usage/breakdown?limit=0", "invalid_limit");
        expectError(ws, "/api/v1/usage/breakdown?limit=101", "invalid_limit");
    }

    @Test
    void managesPrices() throws Exception {
        Workspace ws = workspace("usage-prices");
        String createdJson = putPrice(ws, "  openai/gpt-4o-mini ", "0.15", "0.6", null, 200);
        assertThat(createdJson).contains("\"inputPerMtok\":0.150000"); // cùng scale với GET (NUMERIC(13, 6))
        JsonNode created = json.readTree(createdJson);
        assertThat(created.get("model").asString()).isEqualTo("openai/gpt-4o-mini");
        assertThat(created.get("currency").asString()).isEqualTo("USD");
        putPrice(ws, "claude-x", "3", "15", "USD", 200);
        JsonNode updated = json.readTree(putPrice(ws, "openai/gpt-4o-mini", "0.2", "0.8", "EUR", 200));
        assertThat(updated.get("currency").asString()).isEqualTo("EUR");

        JsonNode list = fetch(ws.owner(), "/api/v1/usage/prices");
        assertThat(keys(list, "model")).containsExactly("claude-x", "openai/gpt-4o-mini");
        assertThat(list.get(1).get("outputPerMtok").decimalValue()).isEqualByComparingTo("0.8");
        assertThat(list.get(1).get("updatedAt").asString()).isNotBlank();

        // Validation
        putPrice(ws, "x", "-1", "0", null, 400);
        putPrice(ws, "x", "0.0000001", "0", null, 400);
        putPrice(ws, "x", "1000001", "0", null, 400);
        putPrice(ws, "x", "1", "1", "usd", 400);
        putPrice(ws, "   ", "1", "1", null, 400);
        putPrice(ws, "x".repeat(201), "1", "1", null, 400);
        mvc.perform(put("/api/v1/usage/prices")
                        .header("Authorization", "Bearer " + ws.owner().token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"model\":\"x\",\"inputPerMtok\":1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("validation_failed"));
        assertThat(fetch(ws.owner(), "/api/v1/usage/prices")).hasSize(2);

        // Xoá (tên model có "/" đi trong query)
        mvc.perform(delete("/api/v1/usage/prices")
                        .param("model", "openai/gpt-4o-mini")
                        .header("Authorization", "Bearer " + ws.owner().token()))
                .andExpect(status().isNoContent());
        mvc.perform(delete("/api/v1/usage/prices")
                        .param("model", "openai/gpt-4o-mini")
                        .header("Authorization", "Bearer " + ws.owner().token()))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/v1/usage/prices")
                        .header("Authorization", "Bearer " + ws.owner().token()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_model"));
        assertThat(keys(fetch(ws.owner(), "/api/v1/usage/prices"), "model")).containsExactly("claude-x");

        // Workspace khác không xoá được giá của ws (404, giá vẫn còn)
        Workspace other = workspace("usage-prices-other");
        mvc.perform(delete("/api/v1/usage/prices")
                        .param("model", "claude-x")
                        .header("Authorization", "Bearer " + other.owner().token()))
                .andExpect(status().isNotFound());
        assertThat(fetch(other.owner(), "/api/v1/usage/prices")).isEmpty();
        assertThat(fetch(ws.owner(), "/api/v1/usage/prices")).hasSize(1);
    }

    // ---------------------------------------------------------------------------------------------------------------

    private Workspace workspace(String prefix) throws Exception {
        String email = prefix + "-" + UUID.randomUUID() + "@example.com";
        Session owner = register(email);
        JsonNode me = json.readTree(getOk(owner, "/api/v1/me"));
        String provider = idOf(postJson(
                owner, "/api/v1/provider-connections", Map.of("name", "Mock", "preset", "mock", "type", "MOCK"), 201));
        return new Workspace(
                owner,
                UUID.fromString(me.get("workspace").get("id").asString()),
                UUID.fromString(me.get("user").get("id").asString()),
                email,
                provider);
    }

    private String assistant(Workspace ws, String name) throws Exception {
        return idOf(postJson(
                ws.owner(),
                "/api/v1/assistants",
                Map.of("name", name, "chatConnectionId", ws.provider(), "chatModel", "mock-chat"),
                201));
    }

    private UUID conversation(UUID workspaceId, UUID assistantId, UUID userId) {
        UUID id = Ids.newId();
        jdbc.update(
                "INSERT INTO conversations (id, workspace_id, assistant_id, user_id, title) VALUES (?, ?, ?, ?, ?)",
                id,
                workspaceId,
                assistantId,
                userId,
                "Usage");
        return id;
    }

    private void message(
            UUID conversationId,
            UUID workspaceId,
            String role,
            String createdAt,
            String model,
            Integer input,
            Integer output) {
        jdbc.update(
                "INSERT INTO messages (id, conversation_id, workspace_id, role, content, status, model, input_tokens,"
                        + " output_tokens, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                Ids.newId(),
                conversationId,
                workspaceId,
                role,
                "nội dung",
                model == null && "ASSISTANT".equals(role) ? "FAILED" : "COMPLETED",
                model,
                input,
                output,
                OffsetDateTime.ofInstant(Instant.parse(createdAt), ZoneOffset.UTC));
    }

    private String putPrice(Workspace ws, String model, String input, String output, String currency, int expected)
            throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("model", model);
        body.put("inputPerMtok", new BigDecimal(input));
        body.put("outputPerMtok", new BigDecimal(output));
        if (currency != null) {
            body.put("currency", currency);
        }
        return mvc.perform(put("/api/v1/usage/prices")
                        .header("Authorization", "Bearer " + ws.owner().token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andExpect(status().is(expected))
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
    }

    private JsonNode fetch(Session session, String url) throws Exception {
        return json.readTree(getOk(session, url));
    }

    private void expectError(Workspace ws, String url, String code) throws Exception {
        mvc.perform(get(url).header("Authorization", "Bearer " + ws.owner().token()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(code));
    }

    private static void assertCosts(JsonNode costs, Map<String, String> expected) {
        Map<String, BigDecimal> actual = new HashMap<>();
        costs.forEach(
                c -> actual.put(c.get("currency").asString(), c.get("amount").decimalValue()));
        assertThat(actual.keySet()).containsExactlyInAnyOrderElementsOf(expected.keySet());
        expected.forEach((currency, amount) ->
                assertThat(actual.get(currency)).as(currency).isEqualByComparingTo(amount));
    }

    private static List<String> keys(JsonNode items) {
        return keys(items, "key");
    }

    private static List<String> keys(JsonNode items, String field) {
        List<String> keys = new ArrayList<>();
        items.forEach(i -> keys.add(i.get(field).asString()));
        return keys;
    }

    private static List<String> strings(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(v -> values.add(v.asString()));
        return values;
    }
}
