package com.tuna.chatbot.platform.provider;

import com.tuna.chatbot.platform.audit.AuditDiff;
import com.tuna.chatbot.platform.audit.AuditLog;
import com.tuna.chatbot.platform.audit.AuditTarget;
import com.tuna.chatbot.platform.engine.EngineClient;
import com.tuna.chatbot.platform.engine.EngineContracts.ProviderSpec;
import com.tuna.chatbot.platform.engine.EngineContracts.ProviderTestRequest;
import com.tuna.chatbot.platform.engine.EngineContracts.ProviderTestResult;
import com.tuna.chatbot.platform.engine.EngineContracts.ProviderType;
import com.tuna.chatbot.platform.provider.domain.ProviderConnection;
import com.tuna.chatbot.platform.provider.internal.ProviderConnectionRepository;
import com.tuna.chatbot.platform.shared.crypto.SecretCipher;
import com.tuna.chatbot.platform.shared.error.ApiException;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * API public của module provider. Là nơi DUY NHẤT giải mã API key (ADR-0005) — key chỉ rời platform-api
 * trong {@link ProviderSpec} gửi tới knowledge-engine qua mạng nội bộ, không bao giờ trả về client.
 */
@Service
public class ProviderConnectionService {

    public record ConnectionView(
            UUID id,
            String name,
            String preset,
            ProviderType type,
            String baseUrl,
            boolean hasApiKey,
            String apiKeyHint,
            String defaultChatModel,
            String defaultEmbeddingModel,
            List<String> extraHeaderNames,
            Instant createdAt,
            Instant updatedAt) {}

    /**
     * {@code apiKey}: null/rỗng khi cập nhật ⇒ giữ key cũ; {@code clearApiKey=true} ⇒ xoá key.
     * {@code extraHeaders}: null khi cập nhật ⇒ giữ nguyên; {@code {}} ⇒ xoá hết.
     */
    public record ConnectionCommand(
            String name,
            String preset,
            ProviderType type,
            String baseUrl,
            String apiKey,
            boolean clearApiKey,
            String defaultChatModel,
            String defaultEmbeddingModel,
            Map<String, String> extraHeaders) {}

    private static final Pattern HEADER_NAME = Pattern.compile("^[A-Za-z0-9-]{1,64}$");
    private static final Set<String> FORBIDDEN_HEADERS = Set.of("host", "content-length", "content-type", "connection");
    private static final TypeReference<Map<String, String>> HEADER_MAP = new TypeReference<>() {};

    private final ProviderConnectionRepository repository;
    private final SecretCipher cipher;
    private final ProviderCatalog catalog;
    private final EngineClient engine;
    private final JsonMapper json;
    private final AuditLog audit;

    public ProviderConnectionService(
            ProviderConnectionRepository repository,
            SecretCipher cipher,
            ProviderCatalog catalog,
            EngineClient engine,
            JsonMapper json,
            AuditLog audit) {
        this.repository = repository;
        this.cipher = cipher;
        this.catalog = catalog;
        this.engine = engine;
        this.json = json;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public List<ConnectionView> list(UUID workspaceId) {
        return repository.findByWorkspaceIdOrderByCreatedAtAsc(workspaceId).stream()
                .map(this::toView)
                .toList();
    }

    @Transactional(readOnly = true)
    public ConnectionView get(UUID workspaceId, UUID id) {
        return toView(require(workspaceId, id));
    }

    @Transactional
    public ConnectionView create(UUID workspaceId, ConnectionCommand command) {
        ProviderConnection connection = new ProviderConnection(workspaceId);
        apply(connection, command, true);
        ConnectionView view = toView(repository.save(connection));
        audit.record(
                workspaceId,
                "provider.created",
                target(view),
                Map.of("preset", view.preset(), "type", view.type().name(), "hasApiKey", view.hasApiKey()));
        return view;
    }

    @Transactional
    public ConnectionView update(UUID workspaceId, UUID id, ConnectionCommand command) {
        ProviderConnection connection = require(workspaceId, id);
        ConnectionView before = toView(connection);
        apply(connection, command, false);
        ConnectionView after = toView(connection);
        // CF-45: không bao giờ ghi key/giá trị header — chỉ "đã thay".
        List<String> changed = new ArrayList<>(AuditDiff.changedFields(before, after, AUDIT_IGNORED));
        boolean apiKeyChanged = blankToNull(command.apiKey()) != null || (command.clearApiKey() && before.hasApiKey());
        if (command.extraHeaders() != null
                && !(command.extraHeaders().isEmpty()
                        && before.extraHeaderNames().isEmpty())) {
            changed.add("extraHeaders");
        }
        if (!changed.isEmpty() || apiKeyChanged) {
            audit.record(
                    workspaceId,
                    "provider.updated",
                    target(after),
                    Map.of("changed", changed, "apiKeyChanged", apiKeyChanged));
        }
        return after;
    }

    /** 409 {@code resource_in_use} nếu knowledge base / trợ lý còn dùng kết nối (FK RESTRICT). */
    @Transactional
    public void delete(UUID workspaceId, UUID id) {
        ProviderConnection connection = require(workspaceId, id);
        audit.record(workspaceId, "provider.deleted", target(toView(connection)), Map.of());
        repository.delete(connection);
        repository.flush(); // 409 ⇒ rollback cả bản ghi audit
    }

    private static final Set<String> AUDIT_IGNORED =
            Set.of("id", "createdAt", "updatedAt", "hasApiKey", "apiKeyHint", "extraHeaderNames");

    private static AuditTarget target(ConnectionView view) {
        return AuditTarget.of("provider", view.id(), view.name());
    }

    /** Giải mã thành {@link ProviderSpec} để gửi engine. Chỉ module nội bộ gọi. */
    @Transactional(readOnly = true)
    public ProviderSpec resolveSpec(UUID workspaceId, UUID id) {
        return toSpec(require(workspaceId, id));
    }

    /** Kiểm tra kết nối dùng được cho embedding (Claude không có API embedding). */
    @Transactional(readOnly = true)
    public void requireEmbeddingCapable(UUID workspaceId, UUID id) {
        if (require(workspaceId, id).getType() == ProviderType.ANTHROPIC) {
            throw ApiException.badRequest(
                    "embedding_not_supported",
                    "Anthropic không hỗ trợ embedding — chọn kết nối khác (OpenAI, Gemini…)");
        }
    }

    /** Kiểm tra kết nối dùng được cho rerank (endpoint /rerank kiểu Cohere/Jina). */
    @Transactional(readOnly = true)
    public void requireRerankCapable(UUID workspaceId, UUID id) {
        if (require(workspaceId, id).getType() != ProviderType.OPENAI_COMPATIBLE) {
            throw ApiException.badRequest(
                    "rerank_not_supported", "Rerank cần kết nối kiểu OpenAI-compatible (Cohere, Jina…)");
        }
    }

    public ProviderTestResult test(UUID workspaceId, UUID id, String kind, String model, Integer dimensions) {
        if (!"chat".equals(kind) && !"embedding".equals(kind)) {
            throw ApiException.badRequest("invalid_kind", "kind phải là 'chat' hoặc 'embedding'");
        }
        ProviderSpec spec = resolveSpec(workspaceId, id);
        return engine.testProvider(new ProviderTestRequest(spec, kind, model, dimensions));
    }

    public List<String> models(UUID workspaceId, UUID id) {
        List<String> models = engine.listModels(resolveSpec(workspaceId, id)).models();
        return models == null ? List.of() : models.stream().sorted().toList();
    }

    // ------------------------------------------------------------------ internals

    private ProviderConnection require(UUID workspaceId, UUID id) {
        return repository
                .findByIdAndWorkspaceId(id, workspaceId)
                .orElseThrow(() -> ApiException.notFound("kết nối nhà cung cấp"));
    }

    private void apply(ProviderConnection connection, ConnectionCommand c, boolean creating) {
        if (c.type() == null) {
            throw ApiException.badRequest("invalid_type", "Thiếu loại nhà cung cấp");
        }
        String preset = blankToNull(c.preset()) == null ? "custom" : c.preset().trim();
        if (catalog.find(preset).isEmpty()) {
            throw ApiException.badRequest("unknown_preset", "Preset không tồn tại: " + preset);
        }
        String baseUrl = normaliseBaseUrl(c.type(), c.baseUrl());
        String headersJson;
        if (c.extraHeaders() == null && !creating) {
            headersJson = connection.getExtraHeadersJson();
        } else {
            Map<String, String> headers = validateHeaders(c.extraHeaders());
            headersJson = headers.isEmpty() ? "{}" : cipher.encrypt(json.writeValueAsString(headers));
        }
        connection.update(
                c.name().trim(),
                preset,
                c.type(),
                baseUrl,
                blankToNull(c.defaultChatModel()),
                blankToNull(c.defaultEmbeddingModel()),
                headersJson);
        String apiKey = blankToNull(c.apiKey());
        if (apiKey != null) {
            connection.setApiKey(cipher.encrypt(apiKey.trim()), SecretCipher.hint(apiKey.trim()));
        } else if (c.clearApiKey() || creating) {
            connection.setApiKey(null, null);
        }
    }

    private static String normaliseBaseUrl(ProviderType type, String raw) {
        String value = blankToNull(raw);
        if (value == null) {
            if (type == ProviderType.OPENAI_COMPATIBLE) {
                throw ApiException.badRequest("base_url_required", "Kết nối OpenAI-compatible cần Base URL");
            }
            return null;
        }
        try {
            URI uri = URI.create(value.trim());
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if (!scheme.equals("http") && !scheme.equals("https") || uri.getHost() == null) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("invalid_base_url", "Base URL phải là URL http(s) hợp lệ");
        }
        return value.trim().replaceAll("/+$", "");
    }

    private static Map<String, String> validateHeaders(Map<String, String> headers) {
        if (headers == null || headers.isEmpty()) {
            return Map.of();
        }
        if (headers.size() > 20) {
            throw ApiException.badRequest("too_many_headers", "Tối đa 20 header bổ sung");
        }
        Map<String, String> result = new TreeMap<>();
        headers.forEach((name, value) -> {
            if (name == null
                    || !HEADER_NAME.matcher(name).matches()
                    || FORBIDDEN_HEADERS.contains(name.toLowerCase(Locale.ROOT))) {
                throw ApiException.badRequest("invalid_header", "Tên header không hợp lệ: " + name);
            }
            if (value == null || value.length() > 4096 || value.contains("\r") || value.contains("\n")) {
                throw ApiException.badRequest("invalid_header", "Giá trị header không hợp lệ: " + name);
            }
            result.put(name, value);
        });
        return result;
    }

    private Map<String, String> readHeaders(ProviderConnection connection) {
        String stored = connection.getExtraHeadersJson();
        if (stored == null || stored.isBlank() || stored.equals("{}")) {
            return Map.of();
        }
        String plain = SecretCipher.isEncrypted(stored) ? cipher.decrypt(stored) : stored;
        return json.readValue(plain, HEADER_MAP);
    }

    private ProviderSpec toSpec(ProviderConnection connection) {
        String apiKey =
                connection.getApiKeyEncrypted() == null ? null : cipher.decrypt(connection.getApiKeyEncrypted());
        return new ProviderSpec(connection.getType(), connection.getBaseUrl(), apiKey, readHeaders(connection));
    }

    private ConnectionView toView(ProviderConnection c) {
        return new ConnectionView(
                c.getId(),
                c.getName(),
                c.getPreset(),
                c.getType(),
                c.getBaseUrl(),
                c.getApiKeyEncrypted() != null,
                c.getApiKeyHint(),
                c.getDefaultChatModel(),
                c.getDefaultEmbeddingModel(),
                List.copyOf(readHeaders(c).keySet()),
                c.getCreatedAt(),
                c.getUpdatedAt());
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
