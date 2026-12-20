package com.tuna.chatbot.platform.conversation;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.tuna.chatbot.platform.conversation.ConversationService.ChatOutcome;
import com.tuna.chatbot.platform.conversation.ConversationService.PreparedChat;
import com.tuna.chatbot.platform.conversation.domain.Message;
import com.tuna.chatbot.platform.engine.EngineClient;
import com.tuna.chatbot.platform.engine.EngineContracts.SseEvent;
import com.tuna.chatbot.platform.shared.error.ApiException;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Chuyển tiếp stream SSE từ knowledge-engine tới client và lưu câu trả lời cuối.
 *
 * <ul>
 *   <li>Event lạ được chuyển tiếp nguyên vẹn (client phải bỏ qua event không biết).
 *   <li>{@code done.answer} là bản cuối có thẩm quyền — được lưu và bổ sung {@code messageId}, {@code conversationId}.
 *   <li>Client ngắt kết nối ⇒ đóng stream tới engine, lưu phần đã sinh với trạng thái CANCELLED.
 * </ul>
 */
@Component
public class ChatRelay {

    /** Đích gửi event tới client. Ném {@link IOException} khi client đã ngắt. */
    @FunctionalInterface
    public interface EventSink {
        void send(String event, String data) throws IOException;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record TokenPayload(String delta) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    /** {@code provider}: {@code primary} | {@code backup} (CF-13 — câu trả lời do provider dự phòng sinh). */
    record Usage(String model, String provider, Integer inputTokens, Integer outputTokens) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record DonePayload(String status, String answer, List<Integer> citations, Usage usage, Integer latencyMs) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record ErrorPayload(String code, String message) {}

    private static final Logger log = LoggerFactory.getLogger(ChatRelay.class);
    private static final TypeReference<LinkedHashMap<String, Object>> JSON_OBJECT = new TypeReference<>() {};
    private static final Set<String> TERMINAL_STATUSES = Set.of("COMPLETED", "FALLBACK", "FAILED");

    private final EngineClient engine;
    private final ConversationService conversations;
    private final ConversationTitler titler;
    private final JsonMapper json;

    public ChatRelay(
            EngineClient engine, ConversationService conversations, ConversationTitler titler, JsonMapper json) {
        this.engine = engine;
        this.conversations = conversations;
        this.titler = titler;
        this.json = json;
    }

    /** Chạy đồng bộ trên thread gọi (virtual thread) cho tới khi stream kết thúc. */
    public void relay(PreparedChat chat, EventSink sink) {
        RunState state = new RunState();
        Consumer<SseEvent> forward = e -> {
            if (state.clientGone) {
                return;
            }
            try {
                sink.send(e.event(), e.data());
            } catch (IOException | RuntimeException ex) {
                state.clientGone = true;
            }
        };

        forward.accept(new SseEvent(
                "conversation",
                json.writeValueAsString(Map.of(
                        "conversationId", chat.conversationId().toString(),
                        "userMessageId", chat.userMessageId().toString()))));

        try {
            engine.streamChat(chat.request(), event -> {
                switch (event.event()) {
                    case "token" -> {
                        String delta = read(event.data(), TokenPayload.class).delta();
                        if (delta != null) {
                            state.partial.append(delta);
                        }
                        forward.accept(event);
                    }
                    case "sources" -> {
                        state.sourcesJson = extractSources(event.data());
                        forward.accept(event);
                    }
                    case "done" -> {
                        forward.accept(new SseEvent("done", finish(chat, event.data(), state)));
                        state.finished = true;
                        return false;
                    }
                    case "error" -> {
                        ErrorPayload error = read(event.data(), ErrorPayload.class);
                        LinkedHashMap<String, Object> payload = readObject(event.data());
                        String traceJson = takeTrace(payload);
                        persistFailure(chat, state, Message.Status.FAILED, error.message(), traceJson);
                        forward.accept(
                                payload.isEmpty() ? event : new SseEvent("error", json.writeValueAsString(payload)));
                        state.finished = true;
                        return false;
                    }
                    default -> forward.accept(event);
                }
                return !state.clientGone;
            });
        } catch (ApiException e) {
            log.warn("Chat run {} failed: {}", chat.request().runId(), e.getMessage());
            if (!state.finished) {
                persistFailure(chat, state, Message.Status.FAILED, e.getMessage(), null);
                forward.accept(errorEvent(e.code(), e.getMessage()));
                state.finished = true;
            }
        } catch (RuntimeException e) {
            log.error("Chat run {} crashed", chat.request().runId(), e);
            if (!state.finished) {
                persistFailure(chat, state, Message.Status.FAILED, "Lỗi nội bộ", null);
                forward.accept(errorEvent("internal_error", "Lỗi nội bộ khi xử lý câu hỏi"));
                state.finished = true;
            }
        }

        if (!state.finished) {
            if (state.clientGone) {
                persistFailure(chat, state, Message.Status.CANCELLED, null, null);
            } else {
                persistFailure(chat, state, Message.Status.FAILED, "Stream kết thúc bất thường", null);
                forward.accept(errorEvent("stream_interrupted", "Kết nối tới dịch vụ xử lý bị gián đoạn"));
            }
        }
    }

    /** Lưu câu trả lời cuối và trả JSON {@code done} đã bổ sung {@code messageId}, {@code conversationId}. */
    private String finish(PreparedChat chat, String rawDone, RunState state) {
        DonePayload done = read(rawDone, DonePayload.class);
        String status =
                done.status() != null && TERMINAL_STATUSES.contains(done.status()) ? done.status() : "COMPLETED";
        String answer = done.answer() != null ? done.answer() : state.partial.toString();
        Usage usage = done.usage() == null ? new Usage(null, null, null, null) : done.usage();
        LinkedHashMap<String, Object> enriched = readObject(rawDone);
        if (enriched.isEmpty()) {
            enriched.put("status", status);
            enriched.put("answer", answer);
        }
        String traceJson = takeTrace(enriched); // lưu theo tin nhắn, không gửi xuống trình duyệt
        UUID messageId = conversations.saveAssistantMessage(
                chat,
                new ChatOutcome(
                        Message.Status.valueOf(status),
                        answer,
                        state.sourcesJson,
                        json.writeValueAsString(done.citations() == null ? List.of() : done.citations()),
                        usage.model(),
                        usage.inputTokens(),
                        usage.outputTokens(),
                        done.latencyMs(),
                        traceJson));
        enriched.put("messageId", messageId.toString());
        enriched.put("conversationId", chat.conversationId().toString());
        if (chat.newConversation() && "COMPLETED".equals(status)) {
            titler.titleAsync(chat, answer, "backup".equals(usage.provider()));
        }
        return json.writeValueAsString(enriched);
    }

    private LinkedHashMap<String, Object> readObject(String data) {
        try {
            LinkedHashMap<String, Object> map = json.readValue(data, JSON_OBJECT);
            return map == null ? new LinkedHashMap<>() : map;
        } catch (JacksonException e) {
            return new LinkedHashMap<>();
        }
    }

    /** CF-34: tách {@code trace} khỏi payload engine; trả JSON để lưu (null nếu không có). */
    private String takeTrace(Map<String, Object> payload) {
        Object trace = payload.remove("trace");
        return trace == null ? null : json.writeValueAsString(trace);
    }

    private void persistFailure(
            PreparedChat chat, RunState state, Message.Status status, String error, String traceJson) {
        String content = state.partial.isEmpty() && error != null ? "⚠️ " + error : state.partial.toString();
        try {
            conversations.saveAssistantMessage(
                    chat, new ChatOutcome(status, content, state.sourcesJson, "[]", null, null, null, null, traceJson));
        } catch (RuntimeException e) {
            log.error("Không lưu được tin nhắn lỗi cho run {}", chat.request().runId(), e);
        }
    }

    private String extractSources(String data) {
        try {
            Object sources = json.readValue(data, JSON_OBJECT).get("sources");
            return sources == null ? "[]" : json.writeValueAsString(sources);
        } catch (JacksonException e) {
            return "[]";
        }
    }

    private <T> T read(String data, Class<T> type) {
        try {
            return json.readValue(data, type);
        } catch (JacksonException e) {
            throw new ApiException(
                    org.springframework.http.HttpStatus.BAD_GATEWAY,
                    "engine_bad_event",
                    "Event không hợp lệ từ engine");
        }
    }

    private SseEvent errorEvent(String code, String message) {
        return new SseEvent("error", json.writeValueAsString(Map.of("code", code, "message", message)));
    }

    private static final class RunState {
        final StringBuilder partial = new StringBuilder();
        String sourcesJson = "[]";
        volatile boolean clientGone;
        boolean finished;
    }
}
