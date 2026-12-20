package com.tuna.chatbot.platform.provider.domain;

import com.tuna.chatbot.platform.engine.EngineContracts.ProviderType;
import com.tuna.chatbot.platform.shared.id.Ids;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/** Kết nối tới một nhà cung cấp LLM. API key lưu dạng mã hoá AES-GCM ({@code v2:<kid>:…}, CF-42) — ADR-0005. */
@Entity
@Table(name = "provider_connections")
public class ProviderConnection {

    @Id
    private UUID id;

    @Column(name = "workspace_id", nullable = false)
    private UUID workspaceId;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false)
    private String preset;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private ProviderType type;

    @Column(name = "base_url")
    private String baseUrl;

    @Column(name = "api_key_encrypted")
    private String apiKeyEncrypted;

    @Column(name = "api_key_hint")
    private String apiKeyHint;

    @Column(name = "default_chat_model")
    private String defaultChatModel;

    @Column(name = "default_embedding_model")
    private String defaultEmbeddingModel;

    @Column(name = "extra_headers_json", nullable = false)
    private String extraHeadersJson = "{}";

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected ProviderConnection() {}

    public ProviderConnection(UUID workspaceId) {
        this.id = Ids.newId();
        this.workspaceId = workspaceId;
        this.createdAt = Instant.now();
        this.updatedAt = createdAt;
    }

    public void update(
            String name,
            String preset,
            ProviderType type,
            String baseUrl,
            String defaultChatModel,
            String defaultEmbeddingModel,
            String extraHeadersJson) {
        this.name = name;
        this.preset = preset;
        this.type = type;
        this.baseUrl = baseUrl;
        this.defaultChatModel = defaultChatModel;
        this.defaultEmbeddingModel = defaultEmbeddingModel;
        this.extraHeadersJson = extraHeadersJson;
        this.updatedAt = Instant.now();
    }

    public void setApiKey(String encrypted, String hint) {
        this.apiKeyEncrypted = encrypted;
        this.apiKeyHint = hint;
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

    public String getPreset() {
        return preset;
    }

    public ProviderType getType() {
        return type;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public String getApiKeyEncrypted() {
        return apiKeyEncrypted;
    }

    public String getApiKeyHint() {
        return apiKeyHint;
    }

    public String getDefaultChatModel() {
        return defaultChatModel;
    }

    public String getDefaultEmbeddingModel() {
        return defaultEmbeddingModel;
    }

    public String getExtraHeadersJson() {
        return extraHeadersJson;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
