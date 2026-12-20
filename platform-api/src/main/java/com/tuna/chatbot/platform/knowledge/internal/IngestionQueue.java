package com.tuna.chatbot.platform.knowledge.internal;

import com.tuna.chatbot.platform.knowledge.domain.Document;
import com.tuna.chatbot.platform.shared.config.AppProperties;
import com.tuna.chatbot.platform.shared.tracing.TraceHeaders;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Limit;
import org.springframework.data.redis.connection.stream.StreamInfo.XInfoGroup;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Đẩy job ingestion vào Redis Stream SAU KHI transaction commit (worker đọc được bản ghi ngay) — ADR-0006.
 *
 * <p>Tự phục hồi (CF-20), chạy định kỳ:
 *
 * <ul>
 *   <li>{@code QUEUED} quá 5 phút ⇒ job chưa vào được Redis (Redis lỗi lúc commit) ⇒ đẩy lại. Bỏ qua khi
 *       consumer group còn {@code lag > 0}: worker chỉ đang chậm/tắt, job vẫn nằm trong stream — tránh dồn bản sao.
 *   <li>{@code PROCESSING} quá {@code app.ingestion-processing-timeout} mà không worker nào chạm tới (engine tự
 *       reclaim/dead-letter message của worker chết — CF-21) ⇒ message đã thất lạc ⇒ về {@code QUEUED} và đẩy lại.
 * </ul>
 *
 * At-least-once: engine xử lý idempotent theo document id.
 */
@Component
public class IngestionQueue {

    /** Event nội bộ module: tài liệu cần (tái) xử lý. */
    public record DocumentQueued(UUID documentId) {}

    /**
     * CF-24: metadata tài liệu đổi (hoặc ingest vừa xong dùng metadata lỗi thời) — engine đồng bộ bản sao
     * ({@code indexed_documents} + payload Qdrant). Job chỉ chứa id: engine tự lấy metadata mới nhất qua HTTP nội bộ.
     */
    public record DocumentMetadataChanged(UUID documentId, UUID knowledgeBaseId) {}

    public static final String TYPE_METADATA = "document_metadata";

    private static final Logger log = LoggerFactory.getLogger(IngestionQueue.class);
    private static final long MAX_LEN = 10_000;
    private static final int BATCH = 100;
    static final Duration QUEUED_STUCK_AFTER = Duration.ofMinutes(5);

    private final StringRedisTemplate redis;
    private final DocumentRepository documents;
    private final ApplicationEventPublisher events;
    private final String stream;
    private final String group;
    private final Duration processingTimeout;
    private final TraceHeaders traceHeaders;

    public IngestionQueue(
            StringRedisTemplate redis,
            DocumentRepository documents,
            ApplicationEventPublisher events,
            AppProperties properties,
            TraceHeaders traceHeaders) {
        this.traceHeaders = traceHeaders;
        this.redis = redis;
        this.documents = documents;
        this.events = events;
        this.stream = properties.ingestionStream();
        this.group = properties.ingestionGroup();
        this.processingTimeout = properties.ingestionProcessingTimeout();
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onDocumentQueued(DocumentQueued event) {
        enqueue(event.documentId());
    }

    /**
     * CF-24: Redis lỗi đúng lúc này ⇒ job mất (chỉ log) — lần sửa metadata / lập chỉ mục lại tiếp theo đồng bộ lại. Engine
     * tắt thì job nằm chờ trong stream.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onMetadataChanged(DocumentMetadataChanged event) {
        try {
            Map<String, String> fields = new LinkedHashMap<>(traceHeaders.current());
            fields.put("type", TYPE_METADATA);
            fields.put("documentId", event.documentId().toString());
            fields.put("knowledgeBaseId", event.knowledgeBaseId().toString());
            redis.opsForStream().add(StreamRecords.string(fields).withStreamKey(stream));
            redis.opsForStream().trim(stream, MAX_LEN, true);
        } catch (RuntimeException e) {
            log.warn("Không đẩy được job đồng bộ metadata cho {}: {}", event.documentId(), e.toString());
        }
    }

    @Scheduled(fixedDelayString = "PT2M", initialDelayString = "PT1M")
    @Transactional
    public void requeueStuck() {
        Instant now = Instant.now();
        requeueStalledProcessing(now);
        requeueLostQueued(now);
    }

    void requeueStalledProcessing(Instant now) {
        Instant before = now.minus(processingTimeout);
        List<Document> stalled =
                documents.findByStatusAndUpdatedAtBefore(Document.Status.PROCESSING, before, Limit.of(BATCH));
        int moved = 0;
        for (Document document : stalled) {
            if (documents.requeueIfStalled(document.getId(), before, now) == 1) {
                events.publishEvent(new DocumentQueued(document.getId())); // XADD sau commit
                moved++;
            }
        }
        if (moved > 0) {
            log.warn("Đưa lại {} tài liệu PROCESSING quá {} vào hàng đợi ingestion", moved, processingTimeout);
        }
    }

    void requeueLostQueued(Instant now) {
        List<Document> stuck = documents.findByStatusAndUpdatedAtBefore(
                Document.Status.QUEUED, now.minus(QUEUED_STUCK_AFTER), Limit.of(BATCH));
        if (stuck.isEmpty()) {
            return;
        }
        if (workersBacklogged()) {
            log.info("{} tài liệu QUEUED đang chờ nhưng worker còn tồn đọng — không đẩy bản sao", stuck.size());
            return;
        }
        int pushed = 0;
        for (Document document : stuck) {
            if (enqueue(document.getId())) {
                document.requeue(); // cập nhật updated_at để không đẩy lại liên tục
                pushed++;
            }
        }
        log.info("Đưa lại {}/{} tài liệu QUEUED vào hàng đợi ingestion", pushed, stuck.size());
    }

    /**
     * {@code true} khi chắc chắn job còn nằm trong stream chờ worker: consumer group chưa tồn tại (worker chưa chạy
     * lần nào — group tạo từ id 0 sẽ đọc hết) hoặc {@code lag > 0}. Không xác định được ⇒ {@code false} (ưu tiên
     * không bỏ sót job; engine idempotent).
     */
    boolean workersBacklogged() {
        try {
            if (!Boolean.TRUE.equals(redis.hasKey(stream))) {
                return false; // stream mất (Redis mất dữ liệu) ⇒ phải đẩy lại
            }
            for (XInfoGroup info : redis.opsForStream().groups(stream)) {
                if (group.equals(info.groupName())) {
                    Object lag = info.getRaw().get("lag");
                    return lag instanceof Number n && n.longValue() > 0;
                }
            }
            return true;
        } catch (RuntimeException e) {
            log.debug("Không đọc được XINFO GROUPS {}: {}", stream, e.toString());
            return false;
        }
    }

    boolean enqueue(UUID documentId) {
        try {
            // CF-50: traceparent (nếu có) để worker nối tiếp trace của request tải lên/lập chỉ mục lại.
            Map<String, String> fields = new LinkedHashMap<>(traceHeaders.current());
            fields.put("documentId", documentId.toString());
            redis.opsForStream().add(StreamRecords.string(fields).withStreamKey(stream));
            redis.opsForStream().trim(stream, MAX_LEN, true);
            return true;
        } catch (RuntimeException e) {
            log.warn("Không đẩy được job ingestion cho {} (sẽ thử lại): {}", documentId, e.toString());
            return false;
        }
    }
}
