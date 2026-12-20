package com.tuna.chatbot.platform.conversation.domain;

import com.tuna.chatbot.platform.shared.id.Ids;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "conversations")
public class Conversation {

    @Id
    private UUID id;

    @Column(name = "workspace_id", nullable = false)
    private UUID workspaceId;

    @Column(name = "assistant_id", nullable = false)
    private UUID assistantId;

    /** Người dùng sở hữu — NULL với hội thoại qua API key (CF-60). Đúng một trong {@code userId}/{@code apiKeyId}. */
    @Column(name = "user_id")
    private UUID userId;

    @Column(name = "api_key_id")
    private UUID apiKeyId;

    /** CF-37: phiên bản system prompt gắn lúc tạo (A hoặc B khi thử nghiệm A/B). */
    @Column(name = "prompt_version_id")
    private UUID promptVersionId;

    @Column(nullable = false)
    private String title;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Conversation() {}

    public Conversation(UUID workspaceId, UUID assistantId, UUID userId, String title) {
        this(workspaceId, assistantId, userId, null, title);
    }

    /** CF-60: hội thoại của khoá API — {@code userId} hoặc {@code apiKeyId}, đúng một khác null. */
    public Conversation(UUID workspaceId, UUID assistantId, UUID userId, UUID apiKeyId, String title) {
        if ((userId == null) == (apiKeyId == null)) {
            throw new IllegalArgumentException("Hội thoại thuộc đúng một người dùng hoặc một khoá API");
        }
        this.id = Ids.newId();
        this.workspaceId = workspaceId;
        this.assistantId = assistantId;
        this.userId = userId;
        this.apiKeyId = apiKeyId;
        this.title = title;
        this.createdAt = Instant.now();
        this.updatedAt = createdAt;
    }

    public void touch() {
        this.updatedAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public UUID getWorkspaceId() {
        return workspaceId;
    }

    public UUID getAssistantId() {
        return assistantId;
    }

    public UUID getUserId() {
        return userId;
    }

    public UUID getApiKeyId() {
        return apiKeyId;
    }

    public UUID getPromptVersionId() {
        return promptVersionId;
    }

    public void pinPromptVersion(UUID promptVersionId) {
        this.promptVersionId = promptVersionId;
    }

    public String getTitle() {
        return title;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
