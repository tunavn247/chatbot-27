package com.tuna.chatbot.platform.assistant.domain;

import com.tuna.chatbot.platform.shared.id.Ids;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** Trợ lý = system prompt + model chat + knowledge base + tham số retrieval. */
@Entity
@Table(name = "assistants")
public class Assistant {

    @Id
    private UUID id;

    @Column(name = "workspace_id", nullable = false)
    private UUID workspaceId;

    @Column(nullable = false)
    private String name;

    private String description;

    @Column(name = "system_prompt", nullable = false)
    private String systemPrompt;

    @Column(name = "chat_connection_id", nullable = false)
    private UUID chatConnectionId;

    @Column(name = "chat_model", nullable = false)
    private String chatModel;

    private BigDecimal temperature;

    @Column(name = "max_tokens", nullable = false)
    private int maxTokens;

    @Column(name = "reasoning_effort")
    private String reasoningEffort;

    @Column(name = "answer_mode", nullable = false)
    private String answerMode;

    @Column(name = "fallback_message", nullable = false)
    private String fallbackMessage;

    @Column(name = "top_k", nullable = false)
    private int topK;

    @Column(name = "score_threshold", nullable = false)
    private BigDecimal scoreThreshold;

    @Column(name = "neighbor_window", nullable = false)
    private int neighborWindow;

    @Column(name = "rerank_connection_id")
    private UUID rerankConnectionId;

    @Column(name = "rerank_model")
    private String rerankModel;

    /** CF-13: provider dự phòng (cả hai cùng null hoặc cùng có giá trị). */
    @Column(name = "backup_connection_id")
    private UUID backupConnectionId;

    @Column(name = "backup_chat_model")
    private String backupChatModel;

    /** CF-24: bộ lọc tài liệu khi truy xuất — tag (any-of, lowercase), loại văn bản (any-of, giữ cách viết). */
    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "filter_tags", nullable = false, columnDefinition = "text[]")
    private String[] filterTags = new String[0];

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(name = "filter_doc_types", nullable = false, columnDefinition = "text[]")
    private String[] filterDocTypes = new String[0];

    @Column(name = "filter_effective_only", nullable = false)
    private boolean filterEffectiveOnly;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "assistant_knowledge_bases", joinColumns = @JoinColumn(name = "assistant_id"))
    @Column(name = "knowledge_base_id")
    private Set<UUID> knowledgeBaseIds = new LinkedHashSet<>();

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Assistant() {}

    public Assistant(UUID workspaceId) {
        this.id = Ids.newId();
        this.workspaceId = workspaceId;
        this.createdAt = Instant.now();
        this.updatedAt = createdAt;
    }

    /** Ghi đè toàn bộ cấu hình (PUT). Giá trị đã được service kiểm tra. */
    @SuppressWarnings("ParameterNumber")
    public void configure(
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
            int topK,
            BigDecimal scoreThreshold,
            int neighborWindow,
            UUID rerankConnectionId,
            String rerankModel,
            UUID backupConnectionId,
            String backupChatModel,
            Collection<UUID> knowledgeBaseIds) {
        this.name = name;
        this.description = description;
        this.systemPrompt = systemPrompt;
        this.chatConnectionId = chatConnectionId;
        this.chatModel = chatModel;
        this.temperature = temperature;
        this.maxTokens = maxTokens;
        this.reasoningEffort = reasoningEffort;
        this.answerMode = answerMode;
        this.fallbackMessage = fallbackMessage;
        this.topK = topK;
        this.scoreThreshold = scoreThreshold;
        this.neighborWindow = neighborWindow;
        this.rerankConnectionId = rerankConnectionId;
        this.rerankModel = rerankModel;
        this.backupConnectionId = backupConnectionId;
        this.backupChatModel = backupChatModel;
        this.knowledgeBaseIds.clear();
        this.knowledgeBaseIds.addAll(knowledgeBaseIds);
        this.updatedAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public UUID getWorkspaceId() {
        return workspaceId;
    }

    public String getName() {
        return name;
    }

    public String getDescription() {
        return description;
    }

    public String getSystemPrompt() {
        return systemPrompt;
    }

    public UUID getChatConnectionId() {
        return chatConnectionId;
    }

    public String getChatModel() {
        return chatModel;
    }

    public BigDecimal getTemperature() {
        return temperature;
    }

    public int getMaxTokens() {
        return maxTokens;
    }

    public String getReasoningEffort() {
        return reasoningEffort;
    }

    public String getAnswerMode() {
        return answerMode;
    }

    public String getFallbackMessage() {
        return fallbackMessage;
    }

    public int getTopK() {
        return topK;
    }

    public BigDecimal getScoreThreshold() {
        return scoreThreshold;
    }

    public int getNeighborWindow() {
        return neighborWindow;
    }

    public UUID getRerankConnectionId() {
        return rerankConnectionId;
    }

    public String getRerankModel() {
        return rerankModel;
    }

    public UUID getBackupConnectionId() {
        return backupConnectionId;
    }

    public String getBackupChatModel() {
        return backupChatModel;
    }

    public Set<UUID> getKnowledgeBaseIds() {
        return Set.copyOf(knowledgeBaseIds);
    }

    /** CF-24: ghi đè bộ lọc tài liệu (giá trị đã được service chuẩn hoá). */
    public void setDocumentFilter(List<String> tags, List<String> docTypes, boolean effectiveOnly) {
        this.filterTags = tags.toArray(String[]::new);
        this.filterDocTypes = docTypes.toArray(String[]::new);
        this.filterEffectiveOnly = effectiveOnly;
    }

    public List<String> getFilterTags() {
        return filterTags == null ? List.of() : List.of(filterTags);
    }

    public List<String> getFilterDocTypes() {
        return filterDocTypes == null ? List.of() : List.of(filterDocTypes);
    }

    public boolean isFilterEffectiveOnly() {
        return filterEffectiveOnly;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
