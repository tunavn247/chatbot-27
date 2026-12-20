package com.tuna.chatbot.platform.conversation.domain;

import com.tuna.chatbot.platform.shared.id.Ids;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.ColumnTransformer;

/**
 * Tin nhắn. {@code sourcesJson}/{@code citationsJson} là cột {@code JSONB} (CF-63): entity giữ chuỗi JSON (đọc/ghi qua
 * {@code JsonMapper} trong service), ghi bằng {@code ?::jsonb}. {@code traceJson} vẫn là TEXT.
 */
@Entity
@Table(name = "messages")
public class Message {

    public enum Role {
        USER,
        ASSISTANT
    }

    public enum Status {
        COMPLETED,
        FALLBACK,
        FAILED,
        CANCELLED
    }

    @Id
    private UUID id;

    @Column(name = "conversation_id", nullable = false)
    private UUID conversationId;

    @Column(name = "workspace_id", nullable = false)
    private UUID workspaceId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Role role;

    @Column(nullable = false)
    private String content;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Status status;

    @Column(name = "sources_json", nullable = false, columnDefinition = "jsonb")
    @ColumnTransformer(write = "?::jsonb")
    private String sourcesJson = "[]";

    @Column(name = "citations_json", nullable = false, columnDefinition = "jsonb")
    @ColumnTransformer(write = "?::jsonb")
    private String citationsJson = "[]";

    private String model;

    @Column(name = "input_tokens")
    private Integer inputTokens;

    @Column(name = "output_tokens")
    private Integer outputTokens;

    @Column(name = "latency_ms")
    private Integer latencyMs;

    @Column(name = "run_id")
    private UUID runId;

    @Column(name = "trace_json")
    private String traceJson;

    @Column(name = "prompt_version_id")
    private UUID promptVersionId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected Message() {}

    private Message(UUID conversationId, UUID workspaceId, Role role, String content, Status status) {
        this.id = Ids.newId();
        this.conversationId = conversationId;
        this.workspaceId = workspaceId;
        this.role = role;
        this.content = content;
        this.status = status;
        this.createdAt = Instant.now();
    }

    public static Message user(UUID conversationId, UUID workspaceId, String content) {
        return new Message(conversationId, workspaceId, Role.USER, content, Status.COMPLETED);
    }

    @SuppressWarnings("ParameterNumber")
    public static Message assistant(
            UUID conversationId,
            UUID workspaceId,
            String content,
            Status status,
            String sourcesJson,
            String citationsJson,
            String model,
            Integer inputTokens,
            Integer outputTokens,
            Integer latencyMs,
            UUID runId) {
        Message m = new Message(conversationId, workspaceId, Role.ASSISTANT, content, status);
        m.sourcesJson = sourcesJson == null ? "[]" : sourcesJson;
        m.citationsJson = citationsJson == null ? "[]" : citationsJson;
        m.model = model;
        m.inputTokens = inputTokens;
        m.outputTokens = outputTokens;
        m.latencyMs = latencyMs;
        m.runId = runId;
        return m;
    }

    /** CF-37: phiên bản system prompt đã sinh câu trả lời này (so sánh A/B). */
    public void attachPromptVersion(UUID promptVersionId) {
        this.promptVersionId = promptVersionId;
    }

    public UUID getPromptVersionId() {
        return promptVersionId;
    }

    /** CF-34: trace của chat run (JSON từ engine), có thể null (run cũ / client ngắt sớm). */
    public void attachTrace(String traceJson) {
        this.traceJson = traceJson;
    }

    public String getTraceJson() {
        return traceJson;
    }

    public UUID getId() {
        return id;
    }

    public UUID getConversationId() {
        return conversationId;
    }

    public UUID getWorkspaceId() {
        return workspaceId;
    }

    public Role getRole() {
        return role;
    }

    public String getContent() {
        return content;
    }

    public Status getStatus() {
        return status;
    }

    public String getSourcesJson() {
        return sourcesJson;
    }

    public String getCitationsJson() {
        return citationsJson;
    }

    public String getModel() {
        return model;
    }

    public Integer getInputTokens() {
        return inputTokens;
    }

    public Integer getOutputTokens() {
        return outputTokens;
    }

    public Integer getLatencyMs() {
        return latencyMs;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
