package com.tuna.chatbot.platform.conversation;

import com.tuna.chatbot.platform.assistant.AssistantService;
import com.tuna.chatbot.platform.assistant.AssistantService.AssistantSnapshot;
import com.tuna.chatbot.platform.assistant.AssistantService.DocumentFilterSettings;
import com.tuna.chatbot.platform.assistant.PromptVersionService;
import com.tuna.chatbot.platform.assistant.PromptVersionService.PromptChoice;
import com.tuna.chatbot.platform.conversation.domain.Conversation;
import com.tuna.chatbot.platform.conversation.domain.Message;
import com.tuna.chatbot.platform.conversation.domain.MessageFeedback;
import com.tuna.chatbot.platform.conversation.internal.ConversationRepository;
import com.tuna.chatbot.platform.conversation.internal.MessageFeedbackRepository;
import com.tuna.chatbot.platform.conversation.internal.MessageRepository;
import com.tuna.chatbot.platform.engine.EngineContracts.AssistantSpec;
import com.tuna.chatbot.platform.engine.EngineContracts.ChatRequest;
import com.tuna.chatbot.platform.engine.EngineContracts.DocumentFilter;
import com.tuna.chatbot.platform.engine.EngineContracts.EmbeddingSpec;
import com.tuna.chatbot.platform.engine.EngineContracts.HistoryMessage;
import com.tuna.chatbot.platform.engine.EngineContracts.KnowledgeBaseRef;
import com.tuna.chatbot.platform.engine.EngineContracts.LlmSpec;
import com.tuna.chatbot.platform.engine.EngineContracts.ProviderSpec;
import com.tuna.chatbot.platform.engine.EngineContracts.RerankSpec;
import com.tuna.chatbot.platform.engine.EngineContracts.RetrievalSpec;
import com.tuna.chatbot.platform.knowledge.DocumentLabels;
import com.tuna.chatbot.platform.knowledge.KnowledgeBaseService;
import com.tuna.chatbot.platform.provider.ProviderConnectionService;
import com.tuna.chatbot.platform.shared.config.AppProperties;
import com.tuna.chatbot.platform.shared.error.ApiException;
import com.tuna.chatbot.platform.shared.id.Ids;
import com.tuna.chatbot.platform.shared.security.CurrentUser;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Hội thoại + tin nhắn + chuẩn bị yêu cầu chat gửi knowledge-engine. */
@Service
public class ConversationService {

    private static final int MAX_CONVERSATIONS = 100;
    private static final int TITLE_LENGTH = 80;
    /** CF-14: độ dài tối đa của tiêu đề do người dùng đặt và của từ khoá tìm kiếm. */
    public static final int MAX_TITLE_LENGTH = 200;

    public static final int MAX_QUERY_LENGTH = 200;
    private static final Set<Message.Status> HISTORY_STATUSES =
            Set.of(Message.Status.COMPLETED, Message.Status.FALLBACK);
    private static final TypeReference<List<Object>> JSON_LIST = new TypeReference<>() {};

    /**
     * CF-60: ai đang chat — người dùng (JWT) hoặc khoá API, đúng một trong {@code userId}/{@code apiKeyId}. Hội thoại
     * chỉ mở lại được bởi đúng chủ của nó.
     */
    public record ChatCaller(UUID workspaceId, UUID userId, UUID apiKeyId, UUID widgetId, UUID widgetVisitorId) {

        public ChatCaller {
            int owners = (userId == null ? 0 : 1) + (apiKeyId == null ? 0 : 1) + (widgetVisitorId == null ? 0 : 1);
            if (workspaceId == null || owners != 1 || (widgetId == null) != (widgetVisitorId == null)) {
                throw new IllegalArgumentException("ChatCaller cần workspace và đúng một chủ thể");
            }
        }

        public static ChatCaller of(CurrentUser user) {
            return new ChatCaller(user.workspaceId(), user.userId(), null, null, null);
        }

        public static ChatCaller apiKey(UUID workspaceId, UUID apiKeyId) {
            return new ChatCaller(workspaceId, null, apiKeyId, null, null);
        }

        /** CF-61: khách ẩn danh của widget nhúng. */
        public static ChatCaller widgetVisitor(UUID workspaceId, UUID widgetId, UUID visitorId) {
            return new ChatCaller(workspaceId, null, null, widgetId, visitorId);
        }
    }

    /** Kết quả chuẩn bị một lượt chat — đã lưu tin nhắn của user. */
    public record PreparedChat(
            UUID workspaceId,
            UUID conversationId,
            UUID userMessageId,
            ChatRequest request,
            boolean newConversation,
            UUID promptVersionId) {

        public PreparedChat(
                UUID workspaceId,
                UUID conversationId,
                UUID userMessageId,
                ChatRequest request,
                boolean newConversation) {
            this(workspaceId, conversationId, userMessageId, request, newConversation, null);
        }
    }

    /** Kết quả cuối của một lượt chat để lưu tin nhắn trợ lý. */
    public record ChatOutcome(
            Message.Status status,
            String content,
            String sourcesJson,
            String citationsJson,
            String model,
            Integer inputTokens,
            Integer outputTokens,
            Integer latencyMs,
            String traceJson) {}

    public record ConversationView(UUID id, UUID assistantId, String title, Instant createdAt, Instant updatedAt) {}

    public record MessageView(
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
            String feedback,
            Instant createdAt) {}

    private final ConversationRepository conversations;
    private final MessageRepository messages;
    private final MessageFeedbackRepository feedback;
    private final AssistantService assistants;
    private final KnowledgeBaseService knowledgeBases;
    private final ProviderConnectionService providers;
    private final AppProperties properties;
    private final JsonMapper json;
    private final List<ChatAdmission> admissions;
    private final ApplicationEventPublisher events;
    private final PromptVersionService promptVersions;

    public ConversationService(
            ConversationRepository conversations,
            MessageRepository messages,
            MessageFeedbackRepository feedback,
            AssistantService assistants,
            KnowledgeBaseService knowledgeBases,
            ProviderConnectionService providers,
            AppProperties properties,
            JsonMapper json,
            List<ChatAdmission> admissions,
            ApplicationEventPublisher events,
            PromptVersionService promptVersions) {
        this.conversations = conversations;
        this.messages = messages;
        this.feedback = feedback;
        this.assistants = assistants;
        this.knowledgeBases = knowledgeBases;
        this.providers = providers;
        this.properties = properties;
        this.json = json;
        this.admissions = List.copyOf(admissions);
        this.events = events;
        this.promptVersions = promptVersions;
    }

    // ------------------------------------------------------------------ chat

    @Transactional
    public PreparedChat prepare(CurrentUser user, UUID assistantId, UUID conversationId, String text) {
        return prepare(ChatCaller.of(user), assistantId, conversationId, text);
    }

    @Transactional
    public PreparedChat prepare(ChatCaller caller, UUID assistantId, UUID conversationId, String text) {
        UUID ws = caller.workspaceId();
        AssistantSnapshot assistant = assistants.snapshot(ws, assistantId);
        String query = text.strip();
        // CF-16: từ chối trước khi ghi gì (hạn mức token…); trợ lý lạ vẫn ra 404 trước.
        admissions.forEach(admission -> admission.admit(ws));

        Conversation conversation;
        List<HistoryMessage> history;
        if (conversationId == null) {
            conversation = conversations.save(new Conversation(
                    ws,
                    assistantId,
                    caller.userId(),
                    caller.apiKeyId(),
                    caller.widgetId(),
                    caller.widgetVisitorId(),
                    title(query)));
            history = List.of();
        } else {
            conversation = requireConversation(caller, conversationId);
            if (!conversation.getAssistantId().equals(assistantId)) {
                throw ApiException.badRequest("assistant_mismatch", "Hội thoại thuộc trợ lý khác");
            }
            history = history(conversation.getId());
            conversation.touch();
        }
        // CF-37: prompt theo phiên bản (A/B) — hội thoại mới được gán biến thể và giữ nó khi hỏi tiếp.
        PromptChoice prompt =
                promptVersions.choose(ws, assistantId, conversation.getPromptVersionId(), conversationId == null);
        if (prompt != null && conversationId == null) {
            conversation.pinPromptVersion(prompt.versionId());
        }
        Message userMessage = messages.save(Message.user(conversation.getId(), ws, query));

        Map<UUID, ProviderSpec> specs = new HashMap<>();
        Function<UUID, ProviderSpec> spec = id -> specs.computeIfAbsent(id, k -> providers.resolveSpec(ws, k));

        List<KnowledgeBaseRef> kbRefs = knowledgeBases.snapshots(ws, assistant.knowledgeBaseIds()).stream()
                .map(kb -> new KnowledgeBaseRef(
                        kb.id(),
                        new EmbeddingSpec(
                                spec.apply(kb.embeddingConnectionId()), kb.embeddingModel(), kb.embeddingDimensions())))
                .toList();
        RerankSpec rerank = assistant.rerankConnectionId() == null
                ? null
                : new RerankSpec(spec.apply(assistant.rerankConnectionId()), assistant.rerankModel());
        int candidateK = Math.min(100, Math.max(30, assistant.topK() * 5));
        LlmSpec backupLlm = assistant.backupConnectionId() == null
                ? null
                : new LlmSpec(
                        spec.apply(assistant.backupConnectionId()),
                        assistant.backupChatModel(),
                        assistant.temperature(),
                        assistant.maxTokens(),
                        assistant.reasoningEffort());

        ChatRequest request = new ChatRequest(
                Ids.newId(),
                ws,
                query,
                history,
                new AssistantSpec(
                        assistant.name(),
                        prompt == null ? assistant.systemPrompt() : prompt.systemPrompt(),
                        assistant.answerMode(),
                        assistant.fallbackMessage()),
                new LlmSpec(
                        spec.apply(assistant.chatConnectionId()),
                        assistant.chatModel(),
                        assistant.temperature(),
                        assistant.maxTokens(),
                        assistant.reasoningEffort()),
                kbRefs,
                new RetrievalSpec(
                        assistant.topK(),
                        candidateK,
                        assistant.scoreThreshold(),
                        assistant.neighborWindow(),
                        rerank,
                        documentFilter(assistant)),
                backupLlm);
        return new PreparedChat(
                ws,
                conversation.getId(),
                userMessage.getId(),
                request,
                conversationId == null,
                prompt == null ? null : prompt.versionId());
    }

    /**
     * CF-24: bộ lọc tài liệu gửi engine — {@code null} khi trợ lý không lọc (engine giữ nguyên truy vấn). Loại văn bản
     * gửi dạng khoá lowercase; "còn hiệu lực" tính theo ngày hiện tại **UTC** (một chỗ quyết định múi giờ).
     */
    static DocumentFilter documentFilter(AssistantSnapshot assistant) {
        DocumentFilterSettings filter = assistant.documentFilter();
        if (filter == null || filter.isEmpty()) {
            return null;
        }
        return new DocumentFilter(
                filter.tags(),
                filter.docTypes().stream().map(DocumentLabels::key).toList(),
                filter.effectiveOnly() ? LocalDate.now(ZoneOffset.UTC) : null);
    }

    @Transactional
    public UUID saveAssistantMessage(PreparedChat chat, ChatOutcome outcome) {
        Message message = messages.save(Message.assistant(
                chat.conversationId(),
                chat.workspaceId(),
                outcome.content() == null ? "" : outcome.content(),
                outcome.status(),
                outcome.sourcesJson(),
                outcome.citationsJson(),
                outcome.model(),
                outcome.inputTokens(),
                outcome.outputTokens(),
                outcome.latencyMs(),
                chat.request().runId()));
        message.attachTrace(outcome.traceJson());
        message.attachPromptVersion(chat.promptVersionId());
        conversations.findById(chat.conversationId()).ifPresent(Conversation::touch);
        // CF-16: listener đồng bộ cộng bộ đếm usage trong cùng transaction.
        events.publishEvent(new AssistantReplySaved(
                chat.workspaceId(), message.getId(), tokens(outcome.inputTokens()), tokens(outcome.outputTokens())));
        return message.getId();
    }

    private static long tokens(Integer value) {
        return value == null || value < 0 ? 0 : value;
    }

    /** CF-18: thay tiêu đề mặc định (cắt từ câu hỏi) bằng tiêu đề LLM sinh. */
    @Transactional
    public boolean replaceDefaultTitle(UUID conversationId, String firstQuestion, String generated) {
        String expected = title(firstQuestion.strip());
        String next = title(generated);
        return !next.isEmpty()
                && !next.equals(expected)
                && conversations.replaceTitle(conversationId, expected, next) == 1;
    }

    // ------------------------------------------------------------------ conversations

    /** Danh sách hội thoại của user (mới hoạt động trước); CF-14: {@code query} lọc theo tiêu đề/nội dung tin nhắn. */
    @Transactional(readOnly = true)
    public List<ConversationView> list(CurrentUser user, UUID assistantId, String query) {
        String q = query == null ? "" : query.strip();
        if (q.length() > MAX_QUERY_LENGTH) {
            throw ApiException.badRequest("query_too_long", "Từ khoá tìm kiếm tối đa " + MAX_QUERY_LENGTH + " ký tự");
        }
        UUID ws = user.workspaceId();
        Limit limit = Limit.of(MAX_CONVERSATIONS);
        List<Conversation> found;
        if (!q.isEmpty()) {
            found = conversations.search(ws, user.userId(), assistantId, likePattern(q), limit);
        } else if (assistantId == null) {
            found = conversations.findByWorkspaceIdAndUserIdOrderByUpdatedAtDesc(ws, user.userId(), limit);
        } else {
            found = conversations.findByWorkspaceIdAndUserIdAndAssistantIdOrderByUpdatedAtDesc(
                    ws, user.userId(), assistantId, limit);
        }
        return found.stream().map(ConversationService::toView).toList();
    }

    /**
     * CF-14: đổi tên hội thoại. Khoảng trắng được gộp; không đổi {@code updatedAt} để danh sách vẫn xếp theo hoạt động
     * chat. Tiêu đề LLM (CF-18) không ghi đè được tên này — xem {@link ConversationRepository#rename}.
     */
    @Transactional
    public ConversationView rename(CurrentUser user, UUID conversationId, String title) {
        Conversation conversation = requireConversation(user, conversationId);
        String next = title.replaceAll("\\s+", " ").strip();
        if (next.isEmpty() || next.length() > MAX_TITLE_LENGTH) {
            throw ApiException.badRequest("invalid_title", "Tiêu đề phải dài từ 1 đến " + MAX_TITLE_LENGTH + " ký tự");
        }
        conversations.rename(conversation.getId(), next);
        return new ConversationView(
                conversation.getId(),
                conversation.getAssistantId(),
                next,
                conversation.getCreatedAt(),
                conversation.getUpdatedAt());
    }

    /** CF-61: tin nhắn của hội thoại khách widget (khôi phục khung chat) — không có đánh giá. */
    @Transactional(readOnly = true)
    public List<MessageView> visitorMessages(ChatCaller caller, UUID conversationId) {
        if (caller.widgetVisitorId() == null) {
            throw new IllegalArgumentException("Chỉ dành cho khách widget");
        }
        Conversation conversation = requireConversation(caller, conversationId);
        return messages.findByConversationIdOrderByCreatedAtAsc(conversation.getId()).stream()
                .map(m -> toView(m, null))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<MessageView> messages(CurrentUser user, UUID conversationId) {
        Conversation conversation = requireConversation(user, conversationId);
        List<Message> found = messages.findByConversationIdOrderByCreatedAtAsc(conversation.getId());
        Map<UUID, String> ratings = found.isEmpty()
                ? Map.of()
                : feedback
                        .findForMessages(
                                user.userId(),
                                found.stream().map(Message::getId).toList())
                        .stream()
                        .collect(Collectors.toMap(f -> f.getId().messageId(), MessageFeedback::getRating));
        return found.stream().map(m -> toView(m, ratings.get(m.getId()))).toList();
    }

    @Transactional
    public void delete(CurrentUser user, UUID conversationId) {
        conversations.delete(requireConversation(user, conversationId));
    }

    @Transactional
    public void rate(CurrentUser user, UUID messageId, String rating, String comment) {
        Message message = messages.findByIdAndWorkspaceId(messageId, user.workspaceId())
                .orElseThrow(() -> ApiException.notFound("tin nhắn"));
        requireConversation(user, message.getConversationId());
        if (message.getRole() != Message.Role.ASSISTANT) {
            throw ApiException.badRequest("not_assistant_message", "Chỉ đánh giá được câu trả lời của trợ lý");
        }
        MessageFeedback.Key key = new MessageFeedback.Key(messageId, user.userId());
        MessageFeedback entity = feedback.findById(key)
                .orElseGet(() -> new MessageFeedback(messageId, user.userId(), user.workspaceId()));
        entity.rate(rating, comment == null || comment.isBlank() ? null : comment.strip());
        feedback.save(entity);
    }

    /** CF-34: trace của câu trả lời — chỉ chủ hội thoại xem được (cùng quy tắc với đánh giá). */
    @Transactional(readOnly = true)
    public String trace(CurrentUser user, UUID messageId) {
        Message message = messages.findByIdAndWorkspaceId(messageId, user.workspaceId())
                .orElseThrow(() -> ApiException.notFound("tin nhắn"));
        requireConversation(user, message.getConversationId());
        if (message.getTraceJson() == null) {
            throw ApiException.notFound("trace");
        }
        return message.getTraceJson();
    }

    // ------------------------------------------------------------------ helpers

    Conversation requireConversation(CurrentUser user, UUID id) {
        return requireConversation(ChatCaller.of(user), id);
    }

    private Conversation requireConversation(ChatCaller caller, UUID id) {
        UUID ws = caller.workspaceId();
        return (caller.userId() != null
                        ? conversations.findByIdAndWorkspaceIdAndUserId(id, ws, caller.userId())
                        : caller.apiKeyId() != null
                                ? conversations.findByIdAndWorkspaceIdAndApiKeyId(id, ws, caller.apiKeyId())
                                : conversations.findByIdAndWorkspaceIdAndWidgetVisitorId(
                                        id, ws, caller.widgetVisitorId()))
                .orElseThrow(() -> ApiException.notFound("hội thoại"));
    }

    /** N tin gần nhất đã hoàn tất, theo thứ tự thời gian (bỏ câu trả lời lỗi/huỷ). */
    private List<HistoryMessage> history(UUID conversationId) {
        int n = Math.max(0, properties.chatHistoryMessages());
        if (n == 0) {
            return List.of();
        }
        List<Message> recent =
                new ArrayList<>(messages.findByConversationIdOrderByCreatedAtDesc(conversationId, Limit.of(n)));
        Collections.reverse(recent);
        return recent.stream()
                .filter(m -> HISTORY_STATUSES.contains(m.getStatus())
                        && !m.getContent().isBlank())
                .map(m -> new HistoryMessage(m.getRole() == Message.Role.USER ? "user" : "assistant", m.getContent()))
                .toList();
    }

    /** Mẫu LIKE "chứa": escape {@code \ % _} của người dùng để chúng được so khớp đúng nghĩa đen. */
    static String likePattern(String text) {
        String escaped = text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return "%" + escaped + "%";
    }

    static String title(String text) {
        String collapsed = text.replaceAll("\\s+", " ").strip();
        if (collapsed.length() <= TITLE_LENGTH) {
            return collapsed;
        }
        return collapsed.substring(0, TITLE_LENGTH - 1).strip() + "…";
    }

    private static ConversationView toView(Conversation c) {
        return new ConversationView(c.getId(), c.getAssistantId(), c.getTitle(), c.getCreatedAt(), c.getUpdatedAt());
    }

    private MessageView toView(Message m, String rating) {
        return new MessageView(
                m.getId(),
                m.getRole().name(),
                m.getContent(),
                m.getStatus().name(),
                parseList(m.getSourcesJson()),
                parseList(m.getCitationsJson()),
                m.getModel(),
                m.getInputTokens(),
                m.getOutputTokens(),
                m.getLatencyMs(),
                rating,
                m.getCreatedAt());
    }

    List<Object> parseList(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            return json.readValue(raw, JSON_LIST);
        } catch (JacksonException e) {
            return List.of();
        }
    }
}
