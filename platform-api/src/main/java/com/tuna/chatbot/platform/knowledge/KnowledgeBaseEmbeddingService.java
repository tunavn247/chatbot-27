package com.tuna.chatbot.platform.knowledge;

import com.tuna.chatbot.platform.audit.AuditLog;
import com.tuna.chatbot.platform.engine.EngineContracts.EmbeddingSpec;
import com.tuna.chatbot.platform.engine.EngineContracts.EmbeddingState;
import com.tuna.chatbot.platform.engine.EngineContracts.ReembedSpec;
import com.tuna.chatbot.platform.knowledge.KnowledgeBaseService.KnowledgeBaseView;
import com.tuna.chatbot.platform.knowledge.domain.Document;
import com.tuna.chatbot.platform.knowledge.domain.KnowledgeBase;
import com.tuna.chatbot.platform.knowledge.domain.KnowledgeBase.EmbeddingTarget;
import com.tuna.chatbot.platform.knowledge.internal.DocumentRepository;
import com.tuna.chatbot.platform.knowledge.internal.KnowledgeBaseRepository;
import com.tuna.chatbot.platform.knowledge.internal.ReembedQueue.PurgeQueued;
import com.tuna.chatbot.platform.knowledge.internal.ReembedQueue.ReembedQueued;
import com.tuna.chatbot.platform.provider.ProviderConnectionService;
import com.tuna.chatbot.platform.shared.error.ApiException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * CF-23 (FR-25): đổi model embedding của knowledge base, zero-downtime.
 *
 * <ul>
 *   <li>Kho chưa có tài liệu READY, hoặc chỉ đổi kết nối trong cùng không gian (model + số chiều) ⇒ chuyển ngay.
 *   <li>Ngược lại ⇒ lưu đích {@code pending*}, {@code RUNNING}, đẩy job {@code reembed} sau commit. Engine nhúng lại chunk
 *       đã lưu vào collection đích, báo tiến độ, rồi gọi {@link #complete} ⇒ hoán đổi nguyên tử trong transaction. Chat
 *       dùng embedding hiện tại cho tới lúc đó.
 *   <li>Trong lúc {@code RUNNING}: chặn tải lên/xoá/lập chỉ mục lại/xoá kho/đổi embedding (409
 *       {@code reembed_in_progress}). Lỗi ⇒ {@code FAILED}, kho vẫn phục vụ bằng embedding cũ; thử lại hoặc huỷ.
 *   <li>Mọi lần bỏ một không gian (hoàn tất, huỷ, chuyển ngay) ⇒ job {@code purge_embedding} dọn point của kho ở
 *       collection đó; engine chỉ xoá khi đó không phải không gian hiện tại của kho.
 * </ul>
 */
@Service
public class KnowledgeBaseEmbeddingService {

    public record ChangeEmbeddingCommand(UUID embeddingConnectionId, String embeddingModel, int embeddingDimensions) {}

    private static final Logger log = LoggerFactory.getLogger(KnowledgeBaseEmbeddingService.class);
    private static final List<Document.Status> IN_FLIGHT = List.of(Document.Status.QUEUED, Document.Status.PROCESSING);

    private final KnowledgeBaseRepository knowledgeBases;
    private final DocumentRepository documents;
    private final ProviderConnectionService providers;
    private final KnowledgeBaseService views;
    private final ApplicationEventPublisher events;
    private final AuditLog audit;

    public KnowledgeBaseEmbeddingService(
            KnowledgeBaseRepository knowledgeBases,
            DocumentRepository documents,
            ProviderConnectionService providers,
            KnowledgeBaseService views,
            ApplicationEventPublisher events,
            AuditLog audit) {
        this.knowledgeBases = knowledgeBases;
        this.documents = documents;
        this.providers = providers;
        this.views = views;
        this.events = events;
        this.audit = audit;
    }

    static ApiException reembedInProgress() {
        return ApiException.conflict(
                "reembed_in_progress",
                "Kho đang được nhúng lại bằng model embedding mới — chờ hoàn tất hoặc huỷ trước khi thay đổi");
    }

    // ------------------------------------------------------------------ public API (OWNER/ADMIN)

    /** Trả view sau thay đổi; {@code view.reembed() != null} ⇔ đã bắt đầu nhúng lại (controller trả 202). */
    @Transactional
    public KnowledgeBaseView change(UUID workspaceId, UUID id, ChangeEmbeddingCommand c) {
        KnowledgeBase kb = lockOwned(workspaceId, id); // 404 trước mọi kiểm tra khác (không lộ tồn tại)
        if (kb.isReembedRunning()) {
            throw reembedInProgress();
        }
        providers.requireEmbeddingCapable(workspaceId, c.embeddingConnectionId());
        String model = c.embeddingModel().trim();
        int dimensions = c.embeddingDimensions();
        EmbeddingTarget current = kb.currentEmbedding();
        if (current.connectionId().equals(c.embeddingConnectionId()) && current.sameSpace(model, dimensions)) {
            throw ApiException.badRequest("embedding_unchanged", "Kho đang dùng đúng kết nối/model/số chiều này");
        }
        requireNoDocumentsInFlight(kb);
        EmbeddingTarget previousTarget = kb.pendingEmbedding(); // đích FAILED trước đó (nếu có) bị thay thế

        long ready = documents.countByKnowledgeBaseIdAndStatusIn(kb.getId(), List.of(Document.Status.READY));
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("fromModel", current.model());
        details.put("fromDimensions", current.dimensions());
        details.put("toModel", model);
        details.put("toDimensions", dimensions);
        details.put("connectionChanged", !current.connectionId().equals(c.embeddingConnectionId()));
        details.put("reembedDocuments", ready == 0 || current.sameSpace(model, dimensions) ? 0 : ready);
        audit.record(
                workspaceId,
                "knowledge_base.embedding_changed",
                KnowledgeBaseService.target(kb.getId(), kb.getName()),
                details);
        if (ready == 0 || current.sameSpace(model, dimensions)) {
            kb.switchEmbedding(c.embeddingConnectionId(), model, dimensions);
            if (!current.sameSpace(model, dimensions)) {
                purge(kb, current); // point của tài liệu FAILED còn sót ở collection cũ
            }
            if (previousTarget != null && !previousTarget.sameSpace(model, dimensions)) {
                purge(kb, previousTarget);
            }
            log.info("Kho {} chuyển embedding ngay sang {}/{}", kb.getId(), model, dimensions);
            return views.view(workspaceId, kb);
        }

        UUID reembedId = kb.startReembed(c.embeddingConnectionId(), model, dimensions, Math.toIntExact(ready));
        if (previousTarget != null && !previousTarget.sameSpace(model, dimensions)) {
            purge(kb, previousTarget);
        }
        events.publishEvent(new ReembedQueued(kb.getId(), reembedId));
        log.info("Kho {} bắt đầu nhúng lại {} tài liệu sang {}/{}", kb.getId(), ready, model, dimensions);
        return views.view(workspaceId, kb);
    }

    /** Chạy lại lần nhúng lại FAILED với cùng đích (engine làm lại từ đầu). */
    @Transactional
    public KnowledgeBaseView retry(UUID workspaceId, UUID id) {
        KnowledgeBase kb = lockOwned(workspaceId, id);
        if (kb.isReembedRunning()) {
            throw reembedInProgress();
        }
        if (kb.getReembedStatus() != KnowledgeBase.ReembedStatus.FAILED) {
            throw ApiException.conflict("no_failed_reembed", "Kho không có lần nhúng lại bị lỗi để thử lại");
        }
        requireNoDocumentsInFlight(kb);
        long ready = documents.countByKnowledgeBaseIdAndStatusIn(kb.getId(), List.of(Document.Status.READY));
        UUID reembedId = kb.restartReembed(Math.toIntExact(ready));
        audit.record(
                workspaceId,
                "knowledge_base.reembed_retried",
                KnowledgeBaseService.target(kb.getId(), kb.getName()),
                Map.of("documents", ready));
        events.publishEvent(new ReembedQueued(kb.getId(), reembedId));
        return views.view(workspaceId, kb);
    }

    /** Huỷ đích đang chờ (RUNNING hoặc FAILED); kho giữ embedding hiện tại, point dở dang ở collection đích được dọn. */
    @Transactional
    public KnowledgeBaseView cancel(UUID workspaceId, UUID id) {
        KnowledgeBase kb = lockOwned(workspaceId, id);
        EmbeddingTarget pending = kb.pendingEmbedding();
        if (pending == null) {
            throw ApiException.conflict("no_pending_embedding", "Kho không có lần đổi embedding nào đang chờ");
        }
        kb.clearReembed();
        audit.record(
                workspaceId,
                "knowledge_base.reembed_cancelled",
                KnowledgeBaseService.target(kb.getId(), kb.getName()),
                Map.of("model", pending.model(), "dimensions", pending.dimensions()));
        purge(kb, pending);
        log.info("Kho {} huỷ đổi embedding sang {}/{}", kb.getId(), pending.model(), pending.dimensions());
        return views.view(workspaceId, kb);
    }

    // ------------------------------------------------------------------ internal API (worker)

    @Transactional(readOnly = true)
    public ReembedSpec reembedSpec(UUID knowledgeBaseId, UUID reembedId) {
        KnowledgeBase kb = knowledgeBases.findById(knowledgeBaseId).orElseThrow(() -> notFound());
        requireRunning(kb, reembedId);
        EmbeddingTarget source = kb.currentEmbedding();
        EmbeddingTarget target = kb.pendingEmbedding();
        return new ReembedSpec(reembedId, kb.getId(), kb.getWorkspaceId(), spec(kb, source), spec(kb, target));
    }

    @Transactional
    public void progress(UUID knowledgeBaseId, UUID reembedId, int done, int total) {
        KnowledgeBase kb = knowledgeBases.findForUpdate(knowledgeBaseId).orElseThrow(() -> notFound());
        requireRunning(kb, reembedId);
        kb.reembedProgress(done, total);
    }

    /** Hoán đổi nguyên tử: embedding hiện tại := đích; dọn collection cũ sau commit (engine cũng tự dọn ngay). */
    @Transactional
    public void complete(UUID knowledgeBaseId, UUID reembedId) {
        KnowledgeBase kb = knowledgeBases.findForUpdate(knowledgeBaseId).orElseThrow(() -> notFound());
        requireRunning(kb, reembedId);
        EmbeddingTarget previous = kb.currentEmbedding();
        kb.completeReembed();
        EmbeddingTarget now = kb.currentEmbedding();
        if (!previous.sameSpace(now.model(), now.dimensions())) {
            purge(kb, previous);
        }
        log.info("Kho {} đã chuyển embedding sang {}/{}", kb.getId(), now.model(), now.dimensions());
    }

    @Transactional
    public void fail(UUID knowledgeBaseId, UUID reembedId, String error) {
        KnowledgeBase kb = knowledgeBases.findForUpdate(knowledgeBaseId).orElseThrow(() -> notFound());
        requireRunning(kb, reembedId);
        String message = error == null || error.isBlank() ? "Lỗi không xác định" : error.strip();
        kb.failReembed(message.length() <= 1000 ? message : message.substring(0, 1000));
        log.warn("Kho {} nhúng lại thất bại: {}", kb.getId(), kb.getReembedError());
    }

    @Transactional(readOnly = true)
    public EmbeddingState embeddingState(UUID knowledgeBaseId) {
        KnowledgeBase kb = knowledgeBases.findById(knowledgeBaseId).orElseThrow(() -> notFound());
        return new EmbeddingState(kb.getId(), kb.getWorkspaceId(), kb.getEmbeddingModel(), kb.getEmbeddingDimensions());
    }

    // ------------------------------------------------------------------ helpers

    private KnowledgeBase lockOwned(UUID workspaceId, UUID id) {
        return knowledgeBases.findForUpdate(id, workspaceId).orElseThrow(() -> notFound());
    }

    private static ApiException notFound() {
        return ApiException.notFound("knowledge base");
    }

    /** Tài liệu đang chờ/đang xử lý đã (hoặc sẽ) lấy spec với embedding cũ ⇒ phải xong trước khi đổi. */
    private void requireNoDocumentsInFlight(KnowledgeBase kb) {
        if (documents.countByKnowledgeBaseIdAndStatusIn(kb.getId(), IN_FLIGHT) > 0) {
            throw ApiException.conflict(
                    "documents_processing", "Kho còn tài liệu đang chờ/đang xử lý — đợi xử lý xong rồi đổi embedding");
        }
    }

    private static void requireRunning(KnowledgeBase kb, UUID reembedId) {
        if (!kb.isRunningReembed(reembedId)) {
            throw ApiException.conflict("reembed_not_running", "Lần nhúng lại này đã bị huỷ, thay thế hoặc kết thúc");
        }
    }

    private EmbeddingSpec spec(KnowledgeBase kb, EmbeddingTarget target) {
        return new EmbeddingSpec(
                providers.resolveSpec(kb.getWorkspaceId(), target.connectionId()), target.model(), target.dimensions());
    }

    private void purge(KnowledgeBase kb, EmbeddingTarget space) {
        events.publishEvent(new PurgeQueued(kb.getId(), kb.getWorkspaceId(), space.model(), space.dimensions()));
    }
}
