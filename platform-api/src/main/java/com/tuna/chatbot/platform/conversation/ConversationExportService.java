package com.tuna.chatbot.platform.conversation;

import com.tuna.chatbot.platform.assistant.AssistantService;
import com.tuna.chatbot.platform.conversation.domain.Conversation;
import com.tuna.chatbot.platform.conversation.domain.Message;
import com.tuna.chatbot.platform.conversation.internal.MessageRepository;
import com.tuna.chatbot.platform.shared.error.ApiException;
import com.tuna.chatbot.platform.shared.security.CurrentUser;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * CF-14: xuất một hội thoại ra Markdown (để đọc/chia sẻ) hoặc JSON (để lưu trữ/xử lý). Chỉ chủ hội thoại xuất được.
 * Không bao giờ xuất {@code trace_json} — dữ liệu gỡ lỗi nội bộ (CF-34).
 */
@Service
public class ConversationExportService {

    /** Phiên bản cấu trúc JSON xuất — tăng khi đổi không tương thích. */
    static final int JSON_EXPORT_VERSION = 1;

    private static final ZoneId DEFAULT_ZONE = ZoneId.of("UTC");
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT);

    enum Format {
        MARKDOWN("md", "text/markdown; charset=UTF-8"),
        JSON("json", "application/json");

        private final String extension;
        private final String contentType;

        Format(String extension, String contentType) {
            this.extension = extension;
            this.contentType = contentType;
        }

        static Format parse(String value) {
            for (Format format : values()) {
                if (format.name().equalsIgnoreCase(value)) {
                    return format;
                }
            }
            throw ApiException.badRequest("unsupported_format", "Định dạng xuất phải là markdown hoặc json");
        }
    }

    /** Tệp xuất: header {@code Content-Type}, {@code Content-Disposition} và nội dung UTF-8. */
    public record ExportedConversation(String contentType, String contentDisposition, String content) {}

    record JsonExport(int version, Instant exportedAt, ConversationMeta conversation, List<JsonMessage> messages) {}

    record ConversationMeta(
            UUID id, UUID assistantId, String assistantName, String title, Instant createdAt, Instant updatedAt) {}

    record JsonMessage(
            UUID id,
            String role,
            String content,
            String status,
            List<Object> sources,
            List<Object> citations,
            String model,
            Integer inputTokens,
            Integer outputTokens,
            Integer latencyMs,
            Instant createdAt) {}

    private final ConversationService conversations;
    private final MessageRepository messages;
    private final AssistantService assistants;
    private final JsonMapper json;

    public ConversationExportService(
            ConversationService conversations,
            MessageRepository messages,
            AssistantService assistants,
            JsonMapper json) {
        this.conversations = conversations;
        this.messages = messages;
        this.assistants = assistants;
        this.json = json;
    }

    /**
     * @param format {@code markdown} | {@code json} (không phân biệt hoa thường)
     * @param timeZone múi giờ IANA để hiển thị thời gian trong Markdown và ngày trong tên tệp; null/rỗng = UTC
     */
    @Transactional(readOnly = true)
    public ExportedConversation export(CurrentUser user, UUID conversationId, String format, String timeZone) {
        Format target = Format.parse(format);
        ZoneId zone = zone(timeZone);
        Conversation conversation = conversations.requireConversation(user, conversationId);
        String assistantName = assistants
                .get(user.workspaceId(), conversation.getAssistantId())
                .name();
        List<Message> found = messages.findByConversationIdOrderByCreatedAtAsc(conversation.getId());
        Instant now = Instant.now();
        String content = target == Format.JSON
                ? json(conversation, assistantName, found, now)
                : markdown(conversation, assistantName, found, now, zone);
        return new ExportedConversation(
                target.contentType,
                ExportFilenames.contentDisposition(
                        conversation.getTitle(), now.atZone(zone).toLocalDate(), target.extension),
                content);
    }

    // ------------------------------------------------------------------ JSON

    private String json(Conversation c, String assistantName, List<Message> found, Instant now) {
        ConversationMeta meta = new ConversationMeta(
                c.getId(), c.getAssistantId(), assistantName, c.getTitle(), c.getCreatedAt(), c.getUpdatedAt());
        List<JsonMessage> items = found.stream()
                .map(m -> new JsonMessage(
                        m.getId(),
                        m.getRole().name(),
                        m.getContent(),
                        m.getStatus().name(),
                        conversations.parseList(m.getSourcesJson()),
                        conversations.parseList(m.getCitationsJson()),
                        m.getModel(),
                        m.getInputTokens(),
                        m.getOutputTokens(),
                        m.getLatencyMs(),
                        m.getCreatedAt()))
                .toList();
        return json.writerWithDefaultPrettyPrinter()
                .writeValueAsString(new JsonExport(JSON_EXPORT_VERSION, now, meta, items));
    }

    // ------------------------------------------------------------------ Markdown

    private String markdown(Conversation c, String assistantName, List<Message> found, Instant now, ZoneId zone) {
        StringBuilder md = new StringBuilder();
        md.append("# ").append(c.getTitle()).append("\n\n");
        md.append("- Trợ lý: ").append(assistantName).append('\n');
        md.append("- Bắt đầu: ").append(format(c.getCreatedAt(), zone)).append('\n');
        md.append("- Xuất lúc: ").append(format(now, zone)).append('\n');
        md.append("- Múi giờ: ").append(zone.getId()).append("\n\n---\n");
        for (Message m : found) {
            boolean user = m.getRole() == Message.Role.USER;
            md.append("\n### ")
                    .append(user ? "Người dùng" : "Trợ lý")
                    .append(" · ")
                    .append(format(m.getCreatedAt(), zone))
                    .append("\n\n");
            md.append(m.getContent().strip()).append('\n');
            if (!user) {
                appendStatus(md, m.getStatus());
                appendSources(md, m);
            }
        }
        return md.toString();
    }

    private static void appendStatus(StringBuilder md, Message.Status status) {
        String note = switch (status) {
            case FALLBACK -> "Không tìm thấy trong tài liệu";
            case FAILED -> "Lỗi khi trả lời";
            case CANCELLED -> "Đã dừng";
            case COMPLETED -> null;
        };
        if (note != null) {
            md.append("\n_").append(note).append("_\n");
        }
    }

    /** Nguồn được trích dẫn trong câu trả lời; câu trả lời không có trích dẫn → mọi nguồn đã truy xuất. */
    private void appendSources(StringBuilder md, Message m) {
        List<Map<?, ?>> sources = conversations.parseList(m.getSourcesJson()).stream()
                .filter(Map.class::isInstance)
                .<Map<?, ?>>map(Map.class::cast)
                .toList();
        List<Object> cited = conversations.parseList(m.getCitationsJson());
        List<Map<?, ?>> shown = cited.isEmpty()
                ? sources
                : sources.stream().filter(s -> cited.contains(s.get("index"))).toList();
        if (shown.isEmpty()) {
            return;
        }
        md.append("\n**Nguồn:**\n\n");
        shown.forEach(s -> md.append("- ").append(sourceLine(s)).append('\n'));
    }

    private static String sourceLine(Map<?, ?> source) {
        StringBuilder line = new StringBuilder();
        if (source.get("index") != null) {
            line.append('[').append(source.get("index")).append("] ");
        }
        line.append(source.get("documentName") instanceof String name ? name : "Tài liệu");
        if (source.get("page") != null) {
            line.append(", trang ").append(source.get("page"));
        }
        if (source.get("heading") instanceof String heading && !heading.isBlank()) {
            line.append(" — ").append(heading.strip());
        }
        return line.toString();
    }

    // ------------------------------------------------------------------ helpers

    private static ZoneId zone(String timeZone) {
        if (timeZone == null || timeZone.isBlank()) {
            return DEFAULT_ZONE;
        }
        try {
            return ZoneId.of(timeZone.strip());
        } catch (DateTimeException e) {
            throw ApiException.badRequest("invalid_time_zone", "Múi giờ không hợp lệ");
        }
    }

    private static String format(Instant instant, ZoneId zone) {
        return TIMESTAMP.format(instant.atZone(zone));
    }
}
