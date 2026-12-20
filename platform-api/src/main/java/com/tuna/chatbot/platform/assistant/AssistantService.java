package com.tuna.chatbot.platform.assistant;

import com.tuna.chatbot.platform.assistant.domain.Assistant;
import com.tuna.chatbot.platform.assistant.internal.AssistantRepository;
import com.tuna.chatbot.platform.audit.AuditDiff;
import com.tuna.chatbot.platform.audit.AuditLog;
import com.tuna.chatbot.platform.audit.AuditTarget;
import com.tuna.chatbot.platform.knowledge.DocumentLabels;
import com.tuna.chatbot.platform.knowledge.KnowledgeBaseService;
import com.tuna.chatbot.platform.provider.ProviderConnectionService;
import com.tuna.chatbot.platform.shared.error.ApiException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** API public của module assistant. */
@Service
public class AssistantService {

    public static final String DEFAULT_FALLBACK =
            "Xin lỗi, tài liệu hiện có chưa đề cập đến nội dung này. Bạn có thể hỏi cách khác hoặc bổ sung tài liệu.";

    private static final Set<String> ANSWER_MODES = Set.of("STRICT", "BALANCED");
    private static final Pattern EFFORT = Pattern.compile("^[a-z]{2,12}$");

    public record AssistantCommand(
            String name,
            String description,
            String systemPrompt,
            UUID chatConnectionId,
            String chatModel,
            BigDecimal temperature,
            Integer maxTokens,
            String reasoningEffort,
            String answerMode,
            String fallbackMessage,
            List<UUID> knowledgeBaseIds,
            Integer topK,
            BigDecimal scoreThreshold,
            Integer neighborWindow,
            UUID rerankConnectionId,
            String rerankModel,
            UUID backupConnectionId,
            String backupChatModel,
            /* CF-24: null = không lọc */
            DocumentFilterSettings documentFilter) {}

    /**
     * CF-24: bộ lọc tài liệu khi truy xuất. {@code tags}/{@code docTypes}: any-of (kết hợp AND giữa hai nhóm);
     * {@code effectiveOnly}: chỉ tài liệu còn hiệu lực tại thời điểm hỏi. Danh sách rỗng + {@code false} = không lọc.
     */
    public record DocumentFilterSettings(List<String> tags, List<String> docTypes, Boolean effectiveOnly) {

        public static final DocumentFilterSettings NONE = new DocumentFilterSettings(List.of(), List.of(), false);

        public DocumentFilterSettings {
            tags = tags == null ? List.of() : List.copyOf(tags);
            docTypes = docTypes == null ? List.of() : List.copyOf(docTypes);
            effectiveOnly = Boolean.TRUE.equals(effectiveOnly);
        }

        public boolean isEmpty() {
            return tags.isEmpty() && docTypes.isEmpty() && !effectiveOnly;
        }
    }

    public record AssistantView(
            UUID id,
            String name,
            String description,
            String systemPrompt,
            UUID chatConnectionId,
            String chatModel,
            BigDecimal temperature,
            int maxTokens,
            String reasoningEffort,
            String answerMode,
            String fallbackMessage,
            List<UUID> knowledgeBaseIds,
            int topK,
            BigDecimal scoreThreshold,
            int neighborWindow,
            UUID rerankConnectionId,
            String rerankModel,
            UUID backupConnectionId,
            String backupChatModel,
            DocumentFilterSettings documentFilter,
            Instant createdAt,
            Instant updatedAt) {}

    /** Bản chụp cấu hình dùng cho một lượt chat (module conversation). */
    public record AssistantSnapshot(
            UUID id,
            String name,
            String systemPrompt,
            UUID chatConnectionId,
            String chatModel,
            BigDecimal temperature,
            int maxTokens,
            String reasoningEffort,
            String answerMode,
            String fallbackMessage,
            List<UUID> knowledgeBaseIds,
            int topK,
            BigDecimal scoreThreshold,
            int neighborWindow,
            UUID rerankConnectionId,
            String rerankModel,
            UUID backupConnectionId,
            String backupChatModel,
            DocumentFilterSettings documentFilter) {}

    private final AssistantRepository repository;
    private final ProviderConnectionService providers;
    private final KnowledgeBaseService knowledgeBases;
    private final AuditLog audit;
    private final PromptVersionService promptVersions;

    public AssistantService(
            AssistantRepository repository,
            ProviderConnectionService providers,
            KnowledgeBaseService knowledgeBases,
            AuditLog audit,
            PromptVersionService promptVersions) {
        this.repository = repository;
        this.providers = providers;
        this.knowledgeBases = knowledgeBases;
        this.audit = audit;
        this.promptVersions = promptVersions;
    }

    @Transactional(readOnly = true)
    public List<AssistantView> list(UUID workspaceId) {
        return repository.findByWorkspaceIdOrderByCreatedAtAsc(workspaceId).stream()
                .map(AssistantService::toView)
                .toList();
    }

    @Transactional(readOnly = true)
    public AssistantView get(UUID workspaceId, UUID id) {
        return toView(require(workspaceId, id));
    }

    @Transactional
    public AssistantView create(UUID workspaceId, AssistantCommand command) {
        Assistant assistant = new Assistant(workspaceId);
        apply(workspaceId, assistant, command);
        AssistantView view = toView(repository.saveAndFlush(assistant));
        promptVersions.recordPrompt(workspaceId, view.id(), view.systemPrompt()); // CF-37: phiên bản 1
        audit.record(workspaceId, "assistant.created", target(view), Map.of("chatModel", view.chatModel()));
        return view;
    }

    @Transactional
    public AssistantView update(UUID workspaceId, UUID id, AssistantCommand command) {
        Assistant assistant = require(workspaceId, id);
        AssistantView before = toView(assistant);
        apply(workspaceId, assistant, command);
        AssistantView after = toView(assistant);
        // CF-37: prompt đổi ⇒ phiên bản mới (409 nếu đang thử nghiệm A/B).
        promptVersions.recordPrompt(workspaceId, id, after.systemPrompt());
        // CF-45: chỉ tên trường đã đổi — không ghi nội dung system prompt.
        List<String> changed = AuditDiff.changedFields(before, after, AUDIT_IGNORED);
        if (!changed.isEmpty()) {
            audit.record(workspaceId, "assistant.updated", target(after), Map.of("changed", changed));
        }
        return after;
    }

    @Transactional
    public void delete(UUID workspaceId, UUID id) {
        Assistant assistant = require(workspaceId, id);
        audit.record(workspaceId, "assistant.deleted", target(toView(assistant)), Map.of());
        repository.delete(assistant);
    }

    private static final Set<String> AUDIT_IGNORED = Set.of("id", "createdAt", "updatedAt");

    private static AuditTarget target(AssistantView view) {
        return AuditTarget.of("assistant", view.id(), view.name());
    }

    @Transactional(readOnly = true)
    public AssistantSnapshot snapshot(UUID workspaceId, UUID id) {
        Assistant a = require(workspaceId, id);
        return new AssistantSnapshot(
                a.getId(),
                a.getName(),
                a.getSystemPrompt(),
                a.getChatConnectionId(),
                a.getChatModel(),
                a.getTemperature(),
                a.getMaxTokens(),
                a.getReasoningEffort(),
                a.getAnswerMode(),
                a.getFallbackMessage(),
                List.copyOf(a.getKnowledgeBaseIds()),
                a.getTopK(),
                a.getScoreThreshold(),
                a.getNeighborWindow(),
                a.getRerankConnectionId(),
                a.getRerankModel(),
                a.getBackupConnectionId(),
                a.getBackupChatModel(),
                filterOf(a));
    }

    private static DocumentFilterSettings filterOf(Assistant a) {
        return new DocumentFilterSettings(a.getFilterTags(), a.getFilterDocTypes(), a.isFilterEffectiveOnly());
    }

    private Assistant require(UUID workspaceId, UUID id) {
        return repository.findByIdAndWorkspaceId(id, workspaceId).orElseThrow(() -> ApiException.notFound("trợ lý"));
    }

    private void apply(UUID workspaceId, Assistant assistant, AssistantCommand c) {
        providers.get(workspaceId, c.chatConnectionId()); // 404 nếu không thuộc workspace
        List<UUID> kbIds = c.knowledgeBaseIds() == null ? List.of() : new ArrayList<>(c.knowledgeBaseIds());
        knowledgeBases.snapshots(workspaceId, kbIds); // 400 nếu có KB lạ

        String answerMode =
                c.answerMode() == null ? "STRICT" : c.answerMode().trim().toUpperCase(java.util.Locale.ROOT);
        if (!ANSWER_MODES.contains(answerMode)) {
            throw ApiException.badRequest("invalid_answer_mode", "answerMode phải là STRICT hoặc BALANCED");
        }
        String effort = blankToNull(c.reasoningEffort());
        if (effort != null && !EFFORT.matcher(effort).matches()) {
            throw ApiException.badRequest(
                    "invalid_reasoning_effort", "reasoningEffort không hợp lệ (vd: low, medium, high)");
        }
        UUID rerankConnectionId = c.rerankConnectionId();
        String rerankModel = blankToNull(c.rerankModel());
        if (rerankConnectionId != null) {
            providers.requireRerankCapable(workspaceId, rerankConnectionId);
            if (rerankModel == null) {
                throw ApiException.badRequest("rerank_model_required", "Chọn model rerank");
            }
        } else {
            rerankModel = null;
        }
        UUID backupConnectionId = c.backupConnectionId();
        String backupModel = blankToNull(c.backupChatModel());
        if (backupConnectionId != null) {
            providers.get(workspaceId, backupConnectionId); // 404 nếu không thuộc workspace
            if (backupModel == null) {
                throw ApiException.badRequest("backup_model_required", "Chọn model cho provider dự phòng");
            }
            if (backupConnectionId.equals(c.chatConnectionId())
                    && backupModel.equals(c.chatModel().trim())) {
                throw ApiException.badRequest(
                        "backup_same_as_primary", "Provider dự phòng phải khác provider chính (kết nối hoặc model)");
            }
        } else {
            backupModel = null;
        }
        // CF-24: PUT ghi đè — null = bỏ lọc. Chuẩn hoá/giới hạn như metadata tài liệu (400
        // invalid_tag/too_many_tags/…).
        DocumentFilterSettings filter = c.documentFilter() == null ? DocumentFilterSettings.NONE : c.documentFilter();
        List<String> filterTags = DocumentLabels.tags(filter.tags());
        List<String> filterDocTypes = DocumentLabels.docTypes(filter.docTypes());
        String fallback = blankToNull(c.fallbackMessage());
        assistant.setDocumentFilter(filterTags, filterDocTypes, filter.effectiveOnly());
        assistant.configure(
                c.name().trim(),
                blankToNull(c.description()),
                c.systemPrompt() == null ? "" : c.systemPrompt().strip(),
                c.chatConnectionId(),
                c.chatModel().trim(),
                c.temperature(),
                c.maxTokens() == null ? 2048 : c.maxTokens(),
                effort,
                answerMode,
                fallback == null ? DEFAULT_FALLBACK : fallback,
                c.topK() == null ? 6 : c.topK(),
                c.scoreThreshold() == null ? new BigDecimal("0.300") : c.scoreThreshold(),
                c.neighborWindow() == null ? 1 : c.neighborWindow(),
                rerankConnectionId,
                rerankModel,
                backupConnectionId,
                backupModel,
                kbIds);
    }

    private static AssistantView toView(Assistant a) {
        return new AssistantView(
                a.getId(),
                a.getName(),
                a.getDescription(),
                a.getSystemPrompt(),
                a.getChatConnectionId(),
                a.getChatModel(),
                a.getTemperature(),
                a.getMaxTokens(),
                a.getReasoningEffort(),
                a.getAnswerMode(),
                a.getFallbackMessage(),
                a.getKnowledgeBaseIds().stream().sorted().toList(),
                a.getTopK(),
                a.getScoreThreshold(),
                a.getNeighborWindow(),
                a.getRerankConnectionId(),
                a.getRerankModel(),
                a.getBackupConnectionId(),
                a.getBackupChatModel(),
                filterOf(a),
                a.getCreatedAt(),
                a.getUpdatedAt());
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
