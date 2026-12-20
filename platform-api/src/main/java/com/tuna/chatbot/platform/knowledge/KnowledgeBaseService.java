package com.tuna.chatbot.platform.knowledge;

import com.tuna.chatbot.platform.audit.AuditLog;
import com.tuna.chatbot.platform.audit.AuditTarget;
import com.tuna.chatbot.platform.engine.EngineClient;
import com.tuna.chatbot.platform.knowledge.domain.Document;
import com.tuna.chatbot.platform.knowledge.domain.KnowledgeBase;
import com.tuna.chatbot.platform.knowledge.domain.KnowledgeBase.EmbeddingTarget;
import com.tuna.chatbot.platform.knowledge.internal.DocumentRepository;
import com.tuna.chatbot.platform.knowledge.internal.FileStorage;
import com.tuna.chatbot.platform.knowledge.internal.KnowledgeBaseRepository;
import com.tuna.chatbot.platform.knowledge.internal.ReembedQueue.PurgeQueued;
import com.tuna.chatbot.platform.provider.ProviderConnectionService;
import com.tuna.chatbot.platform.shared.error.ApiException;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** API public của module knowledge: knowledge base. */
@Service
public class KnowledgeBaseService {

    public record DocumentStats(long total, long ready, long processing, long failed) {}

    /**
     * CF-23: lần đổi embedding đang chờ. {@code status}: {@code RUNNING} (đang nhúng lại — kho vẫn dùng embedding hiện
     * tại, chặn thay đổi nội dung) | {@code FAILED} (vẫn dùng embedding hiện tại; thử lại hoặc huỷ). {@code done/total}:
     * số tài liệu đã nhúng lại / cần nhúng lại.
     */
    public record ReembedView(
            String status,
            UUID embeddingConnectionId,
            String embeddingModel,
            int embeddingDimensions,
            int done,
            int total,
            String error,
            Instant startedAt,
            Instant updatedAt) {}

    public record KnowledgeBaseView(
            UUID id,
            String name,
            String description,
            UUID embeddingConnectionId,
            String embeddingModel,
            int embeddingDimensions,
            int chunkSize,
            int chunkOverlap,
            DocumentStats documents,
            ReembedView reembed,
            Instant createdAt,
            Instant updatedAt) {}

    public record CreateCommand(
            String name,
            String description,
            UUID embeddingConnectionId,
            String embeddingModel,
            int embeddingDimensions,
            Integer chunkSize,
            Integer chunkOverlap) {}

    /** Thông tin tối thiểu để module khác dựng yêu cầu retrieval. */
    public record KnowledgeBaseSnapshot(
            UUID id, String name, UUID embeddingConnectionId, String embeddingModel, int embeddingDimensions) {}

    private final KnowledgeBaseRepository knowledgeBases;
    private final DocumentRepository documents;
    private final ProviderConnectionService providers;
    private final EngineClient engine;
    private final FileStorage storage;
    private final ApplicationEventPublisher events;
    private final AuditLog audit;

    public KnowledgeBaseService(
            KnowledgeBaseRepository knowledgeBases,
            DocumentRepository documents,
            ProviderConnectionService providers,
            EngineClient engine,
            FileStorage storage,
            ApplicationEventPublisher events,
            AuditLog audit) {
        this.knowledgeBases = knowledgeBases;
        this.documents = documents;
        this.providers = providers;
        this.engine = engine;
        this.storage = storage;
        this.events = events;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public List<KnowledgeBaseView> list(UUID workspaceId) {
        Map<UUID, DocumentStats> stats = stats(workspaceId);
        return knowledgeBases.findByWorkspaceIdOrderByCreatedAtAsc(workspaceId).stream()
                .map(kb -> toView(kb, stats.get(kb.getId())))
                .toList();
    }

    @Transactional(readOnly = true)
    public KnowledgeBaseView get(UUID workspaceId, UUID id) {
        return toView(require(workspaceId, id), stats(workspaceId).get(id));
    }

    @Transactional
    public KnowledgeBaseView create(UUID workspaceId, CreateCommand c) {
        providers.requireEmbeddingCapable(workspaceId, c.embeddingConnectionId());
        int chunkSize = c.chunkSize() == null ? 500 : c.chunkSize();
        int chunkOverlap = c.chunkOverlap() == null ? Math.min(60, chunkSize / 8) : c.chunkOverlap();
        if (chunkOverlap * 2 > chunkSize) {
            throw ApiException.badRequest("invalid_chunk_overlap", "chunkOverlap phải ≤ một nửa chunkSize");
        }
        KnowledgeBase kb = new KnowledgeBase(
                workspaceId,
                c.name().trim(),
                blankToNull(c.description()),
                c.embeddingConnectionId(),
                c.embeddingModel().trim(),
                c.embeddingDimensions(),
                chunkSize,
                chunkOverlap);
        KnowledgeBaseView view = toView(knowledgeBases.save(kb), null);
        audit.record(
                workspaceId,
                "knowledge_base.created",
                target(view.id(), view.name()),
                Map.of("embeddingModel", view.embeddingModel(), "embeddingDimensions", view.embeddingDimensions()));
        return view;
    }

    static AuditTarget target(UUID id, String name) {
        return AuditTarget.of("knowledge_base", id, name);
    }

    /** Chỉ đổi tên/mô tả — đổi embedding qua {@link KnowledgeBaseEmbeddingService} (CF-23). */
    @Transactional
    public KnowledgeBaseView update(UUID workspaceId, UUID id, String name, String description) {
        KnowledgeBase kb = require(workspaceId, id);
        String oldName = kb.getName();
        String oldDescription = kb.getDescription();
        kb.rename(name.trim(), blankToNull(description));
        List<String> changed = new java.util.ArrayList<>();
        if (!oldName.equals(kb.getName())) {
            changed.add("name");
        }
        if (!java.util.Objects.equals(oldDescription, kb.getDescription())) {
            changed.add("description");
        }
        if (!changed.isEmpty()) {
            audit.record(workspaceId, "knowledge_base.updated", target(id, kb.getName()), Map.of("changed", changed));
        }
        return toView(kb, stats(workspaceId).get(id));
    }

    /**
     * Xoá dữ liệu chỉ mục ở engine trước (lỗi ⇒ 502, chưa xoá gì), rồi xoá DB (cascade) và tệp gốc. CF-23: đang nhúng
     * lại ⇒ 409 (huỷ trước); có đích FAILED ⇒ sau commit dọn point dở dang ở collection đích.
     */
    @Transactional
    public void delete(UUID workspaceId, UUID id) {
        KnowledgeBase kb = knowledgeBases
                .findForUpdate(id, workspaceId)
                .orElseThrow(() -> ApiException.notFound("knowledge base"));
        if (kb.isReembedRunning()) {
            throw KnowledgeBaseEmbeddingService.reembedInProgress();
        }
        EmbeddingTarget pending = kb.pendingEmbedding();
        if (pending != null) {
            events.publishEvent(
                    new PurgeQueued(kb.getId(), kb.getWorkspaceId(), pending.model(), pending.dimensions()));
        }
        List<Document> docs = documents.findByKnowledgeBaseId(kb.getId());
        audit.record(
                workspaceId,
                "knowledge_base.deleted",
                target(kb.getId(), kb.getName()),
                Map.of("documents", docs.size()));
        docs.forEach(d -> engine.deleteDocument(d.getId()));
        documents.deleteAll(docs);
        knowledgeBases.delete(kb);
        knowledgeBases.flush();
        docs.forEach(d -> storage.delete(d.getStorageKey()));
    }

    /** Snapshot các KB thuộc workspace; thiếu id nào ⇒ 400 (tránh tham chiếu chéo workspace). */
    @Transactional(readOnly = true)
    public List<KnowledgeBaseSnapshot> snapshots(UUID workspaceId, Collection<UUID> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        Set<UUID> wanted = new LinkedHashSet<>(ids);
        List<KnowledgeBase> found = knowledgeBases.findByWorkspaceIdAndIdIn(workspaceId, wanted);
        if (found.size() != wanted.size()) {
            throw ApiException.badRequest("unknown_knowledge_base", "Có knowledge base không tồn tại trong workspace");
        }
        return found.stream()
                .map(kb -> new KnowledgeBaseSnapshot(
                        kb.getId(),
                        kb.getName(),
                        kb.getEmbeddingConnectionId(),
                        kb.getEmbeddingModel(),
                        kb.getEmbeddingDimensions()))
                .toList();
    }

    KnowledgeBase require(UUID workspaceId, UUID id) {
        return knowledgeBases
                .findByIdAndWorkspaceId(id, workspaceId)
                .orElseThrow(() -> ApiException.notFound("knowledge base"));
    }

    private Map<UUID, DocumentStats> stats(UUID workspaceId) {
        Map<UUID, long[]> counts = new HashMap<>();
        for (Object[] row : documents.countByKnowledgeBaseAndStatus(workspaceId)) {
            long[] c = counts.computeIfAbsent((UUID) row[0], k -> new long[4]);
            long n = ((Number) row[2]).longValue();
            c[0] += n;
            switch ((Document.Status) row[1]) {
                case READY -> c[1] += n;
                case QUEUED, PROCESSING -> c[2] += n;
                case FAILED -> c[3] += n;
            }
        }
        Map<UUID, DocumentStats> result = new HashMap<>();
        counts.forEach((k, c) -> result.put(k, new DocumentStats(c[0], c[1], c[2], c[3])));
        return result;
    }

    /** View sau khi thay đổi trong cùng transaction (dùng bởi {@link KnowledgeBaseEmbeddingService}). */
    KnowledgeBaseView view(UUID workspaceId, KnowledgeBase kb) {
        return toView(kb, stats(workspaceId).get(kb.getId()));
    }

    private static KnowledgeBaseView toView(KnowledgeBase kb, DocumentStats stats) {
        return new KnowledgeBaseView(
                kb.getId(),
                kb.getName(),
                kb.getDescription(),
                kb.getEmbeddingConnectionId(),
                kb.getEmbeddingModel(),
                kb.getEmbeddingDimensions(),
                kb.getChunkSize(),
                kb.getChunkOverlap(),
                stats == null ? new DocumentStats(0, 0, 0, 0) : stats,
                reembedView(kb),
                kb.getCreatedAt(),
                kb.getUpdatedAt());
    }

    private static ReembedView reembedView(KnowledgeBase kb) {
        EmbeddingTarget pending = kb.pendingEmbedding();
        if (pending == null) {
            return null;
        }
        return new ReembedView(
                kb.getReembedStatus().name(),
                pending.connectionId(),
                pending.model(),
                pending.dimensions(),
                kb.getReembedDone(),
                kb.getReembedTotal(),
                kb.getReembedError(),
                kb.getReembedStartedAt(),
                kb.getReembedUpdatedAt());
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
