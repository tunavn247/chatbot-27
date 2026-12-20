package com.tuna.chatbot.platform.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tuna.chatbot.platform.knowledge.domain.KnowledgeBase;
import com.tuna.chatbot.platform.knowledge.internal.ReembedQueue.PurgeQueued;
import com.tuna.chatbot.platform.knowledge.internal.ReembedQueue.ReembedQueued;
import com.tuna.chatbot.platform.shared.config.AppProperties;
import com.tuna.chatbot.platform.shared.tracing.TraceHeaders;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Limit;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

/** CF-23: định dạng job nhúng lại/dọn point và tự phục hồi lần nhúng lại bị kẹt. */
@SuppressWarnings("unchecked")
class ReembedQueueTest {

    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final StreamOperations<String, Object, Object> streams = mock(StreamOperations.class);
    private final KnowledgeBaseRepository knowledgeBases = mock(KnowledgeBaseRepository.class);
    private final List<Object> published = new ArrayList<>();
    private final ApplicationEventPublisher events = published::add;
    private ReembedQueue queue;

    @BeforeEach
    void setUp() {
        when(redis.opsForStream()).thenReturn((StreamOperations) streams);
        AppProperties properties = new AppProperties(
                null, "k", null, null, "t", null, null, List.of(), true, null, null, Duration.ofMinutes(30), 10, null);
        queue = new ReembedQueue(redis, knowledgeBases, events, properties, TraceHeaders.noop());
    }

    private static KnowledgeBase running() {
        KnowledgeBase kb = new KnowledgeBase(UUID.randomUUID(), "KB", null, UUID.randomUUID(), "m", 8, 500, 60);
        kb.startReembed(UUID.randomUUID(), "m2", 16, 3);
        return kb;
    }

    @Test
    void jobsCarryOnlyIdsAndSpaceNeverSecrets() {
        UUID kb = UUID.randomUUID();
        UUID reembed = UUID.randomUUID();
        UUID ws = UUID.randomUUID();
        when(streams.add(any(MapRecord.class))).thenReturn(null);

        queue.onReembedQueued(new ReembedQueued(kb, reembed));
        queue.onPurgeQueued(new PurgeQueued(kb, ws, "text-embedding-3-small", 1536));

        ArgumentCaptor<MapRecord<String, String, String>> records = ArgumentCaptor.forClass(MapRecord.class);
        verify(streams, times(2)).add(records.capture());
        assertThat(records.getAllValues().get(0).getStream()).isEqualTo("ingestion:jobs");
        assertThat(records.getAllValues().get(0).getValue())
                .isEqualTo(
                        Map.of("type", "reembed", "knowledgeBaseId", kb.toString(), "reembedId", reembed.toString()));
        assertThat(records.getAllValues().get(1).getValue())
                .isEqualTo(Map.of(
                        "type",
                        "purge_embedding",
                        "knowledgeBaseId",
                        kb.toString(),
                        "workspaceId",
                        ws.toString(),
                        "model",
                        "text-embedding-3-small",
                        "dimensions",
                        "1536"));
        verify(streams, times(2)).trim(eq("ingestion:jobs"), anyLong(), anyBoolean());
    }

    @Test
    void redisFailureIsSwallowed() {
        when(streams.add(any(MapRecord.class))).thenThrow(new IllegalStateException("redis down"));
        assertThat(queue.add(Map.of("type", "reembed", "knowledgeBaseId", "x"))).isFalse();
    }

    @Test
    void stalledRunningReembedIsRequeuedConditionally() {
        KnowledgeBase moved = running();
        KnowledgeBase raced = running(); // engine vừa báo tiến độ/hoàn tất giữa lúc đọc và ghi
        Instant now = Instant.parse("2026-12-06T10:00:00Z");
        Instant before = now.minus(Duration.ofMinutes(30));
        when(knowledgeBases.findByReembedStatusAndReembedUpdatedAtBefore(
                        eq(KnowledgeBase.ReembedStatus.RUNNING), eq(before), any(Limit.class)))
                .thenReturn(List.of(moved, raced));
        when(knowledgeBases.touchStalledReembed(moved.getId(), moved.getReembedId(), before, now))
                .thenReturn(1);
        when(knowledgeBases.touchStalledReembed(raced.getId(), raced.getReembedId(), before, now))
                .thenReturn(0);

        queue.requeueStalled(now);

        assertThat(published).containsExactly(new ReembedQueued(moved.getId(), moved.getReembedId()));
        verify(streams, never()).add(any(MapRecord.class)); // XADD chỉ sau commit
    }
}
