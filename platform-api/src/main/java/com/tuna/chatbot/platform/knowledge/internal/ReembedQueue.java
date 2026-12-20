package com.tuna.chatbot.platform.knowledge.internal;

import com.tuna.chatbot.platform.knowledge.domain.KnowledgeBase;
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
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * CF-23: job nhúng lại / dọn point trên cùng stream {@code ingestion:jobs} (phân biệt bằng trường {@code type}; job
 * ingestion cũ không có {@code type}). Gửi SAU KHI commit. Job chỉ chứa id — engine lấy spec (có API key) qua HTTP nội
 * bộ, không bao giờ đi qua Redis.
 *
 * <ul>
 *   <li>{@code type=reembed, knowledgeBaseId, reembedId}: nhúng lại mọi chunk của kho vào không gian đích.
 *   <li>{@code type=purge_embedding, knowledgeBaseId, workspaceId, model, dimensions}: xoá point của kho trong collection
 *       của không gian đó — engine chỉ xoá khi đó KHÔNG phải không gian hiện tại của kho (hỏi lại platform-api).
 * </ul>
 *
 * Tự phục hồi: RUNNING không có tiến độ quá {@code app.ingestion-processing-timeout} ⇒ job coi như thất lạc ⇒ đẩy lại
 * cùng {@code reembedId} (engine chạy lại từ đầu, idempotent).
 */
@Component
public class ReembedQueue {

    public static final String TYPE_REEMBED = "reembed";
    public static final String TYPE_PURGE = "purge_embedding";

    /** Event nội bộ module: cần chạy (lại) lần nhúng lại {@code reembedId}. */
    public record ReembedQueued(UUID knowledgeBaseId, UUID reembedId) {}

    /** Event nội bộ module: dọn point của kho trong không gian {@code model}/{@code dimensions}. */
    public record PurgeQueued(UUID knowledgeBaseId, UUID workspaceId, String model, int dimensions) {}

    private static final Logger log = LoggerFactory.getLogger(ReembedQueue.class);
    private static final long MAX_LEN = 10_000;
    private static final int BATCH = 50;

    private final StringRedisTemplate redis;
    private final KnowledgeBaseRepository knowledgeBases;
    private final ApplicationEventPublisher events;
    private final TraceHeaders traceHeaders;
    private final String stream;
    private final Duration stallTimeout;

    public ReembedQueue(
            StringRedisTemplate redis,
            KnowledgeBaseRepository knowledgeBases,
            ApplicationEventPublisher events,
            AppProperties properties,
            TraceHeaders traceHeaders) {
        this.redis = redis;
        this.knowledgeBases = knowledgeBases;
        this.events = events;
        this.traceHeaders = traceHeaders;
        this.stream = properties.ingestionStream();
        this.stallTimeout = properties.ingestionProcessingTimeout();
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onReembedQueued(ReembedQueued event) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("type", TYPE_REEMBED);
        fields.put("knowledgeBaseId", event.knowledgeBaseId().toString());
        fields.put("reembedId", event.reembedId().toString());
        add(fields);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onPurgeQueued(PurgeQueued event) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("type", TYPE_PURGE);
        fields.put("knowledgeBaseId", event.knowledgeBaseId().toString());
        fields.put("workspaceId", event.workspaceId().toString());
        fields.put("model", event.model());
        fields.put("dimensions", Integer.toString(event.dimensions()));
        add(fields);
    }

    @Scheduled(fixedDelayString = "PT2M", initialDelayString = "PT1M")
    @Transactional
    public void requeueStalled() {
        requeueStalled(Instant.now());
    }

    void requeueStalled(Instant now) {
        Instant before = now.minus(stallTimeout);
        List<KnowledgeBase> stalled = knowledgeBases.findByReembedStatusAndReembedUpdatedAtBefore(
                KnowledgeBase.ReembedStatus.RUNNING, before, Limit.of(BATCH));
        int moved = 0;
        for (KnowledgeBase kb : stalled) {
            if (knowledgeBases.touchStalledReembed(kb.getId(), kb.getReembedId(), before, now) == 1) {
                events.publishEvent(new ReembedQueued(kb.getId(), kb.getReembedId())); // XADD sau commit
                moved++;
            }
        }
        if (moved > 0) {
            log.warn("Đưa lại {} lần nhúng lại không có tiến độ quá {} vào hàng đợi", moved, stallTimeout);
        }
    }

    boolean add(Map<String, String> jobFields) {
        try {
            Map<String, String> fields = new LinkedHashMap<>(traceHeaders.current());
            fields.putAll(jobFields);
            redis.opsForStream().add(StreamRecords.string(fields).withStreamKey(stream));
            redis.opsForStream().trim(stream, MAX_LEN, true);
            return true;
        } catch (RuntimeException e) {
            // reembed: job định kỳ ở trên đẩy lại; purge: point thừa còn lại tới lần dọn sau (không ảnh hưởng truy
            // vấn).
            log.warn(
                    "Không đẩy được job {} cho knowledge base {}: {}",
                    jobFields.get("type"),
                    jobFields.get("knowledgeBaseId"),
                    e.toString());
            return false;
        }
    }
}
