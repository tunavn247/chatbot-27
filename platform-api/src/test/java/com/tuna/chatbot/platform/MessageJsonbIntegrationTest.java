package com.tuna.chatbot.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.tuna.chatbot.platform.engine.EngineContracts.SseEvent;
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

/** CF-63: nguồn/trích dẫn lưu JSONB — truy vấn được bên trong, API đọc ra không đổi. */
class MessageJsonbIntegrationTest extends IntegrationTestSupport {

    @Autowired
    JdbcTemplate jdbc;

    @Test
    void sourcesAndCitationsAreQueryableJsonb() throws Exception {
        Session s = register("jsonb-" + UUID.randomUUID() + "@example.com");
        String provider = idOf(postJson(
                s, "/api/v1/provider-connections", Map.of("name", "Mock", "preset", "mock", "type", "MOCK"), 201));
        String assistant = idOf(postJson(
                s,
                "/api/v1/assistants",
                Map.of("name", "Jsonb", "chatConnectionId", provider, "chatModel", "mock-chat"),
                201));
        String document = "quy-che-" + UUID.randomUUID() + ".pdf";
        doAnswer(inv -> {
                    Predicate<SseEvent> listener = inv.getArgument(1);
                    listener.test(new SseEvent(
                            "sources",
                            "{\"sources\":[{\"index\":1,\"documentName\":\"" + document + "\",\"page\":3},"
                                    + "{\"index\":2,\"documentName\":\"khac.pdf\"}]}"));
                    listener.test(new SseEvent(
                            "done",
                            "{\"status\":\"COMPLETED\",\"answer\":\"Tối đa 60 ngày [1].\",\"citations\":[1],"
                                    + "\"usage\":{\"model\":\"mock-chat\"},\"latencyMs\":1}"));
                    return null;
                })
                .when(engine)
                .streamChat(any(), any());
        MvcResult started = mvc.perform(post("/api/v1/chat/stream")
                        .header("Authorization", "Bearer " + s.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .content(json.writeValueAsString(Map.of("assistantId", assistant, "message", "Thử việc?"))))
                .andReturn();
        started.getAsyncResult(10_000);
        mvc.perform(asyncDispatch(started)).andExpect(status().isOk());

        Map<String, Object> row = jdbc.queryForMap("""
                select m.id, m.conversation_id, jsonb_typeof(m.sources_json) as sources_type,
                       jsonb_array_length(m.citations_json) as cited, m.sources_json -> 0 ->> 'page' as first_page
                from messages m
                where m.role = 'ASSISTANT' and m.sources_json @> ?::jsonb
                """, "[{\"documentName\":\"" + document + "\"}]");
        assertThat(row.get("sources_type")).isEqualTo("array");
        assertThat(row.get("cited")).isEqualTo(1);
        assertThat(row.get("first_page")).isEqualTo("3");

        // Người dùng không có lượt trả lời → mặc định '[]' của cột JSONB.
        Integer emptyUserRows = jdbc.queryForObject(
                "select count(*) from messages where conversation_id = ? and role = 'USER'"
                        + " and sources_json = '[]'::jsonb and citations_json = '[]'::jsonb",
                Integer.class,
                row.get("conversation_id"));
        assertThat(emptyUserRows).isEqualTo(1);

        JsonNode messages =
                json.readTree(getOk(s, "/api/v1/conversations/" + row.get("conversation_id") + "/messages"));
        JsonNode answer = messages.get(1);
        assertThat(answer.get("sources").get(0).get("documentName").asString()).isEqualTo(document);
        assertThat(answer.get("sources").get(0).get("page").asInt()).isEqualTo(3);
        assertThat(answer.get("citations").get(0).asInt()).isEqualTo(1);
        assertThat(List.of(answer.get("sources").size(), answer.get("citations").size()))
                .containsExactly(2, 1);
    }
}
