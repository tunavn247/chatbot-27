package com.tuna.chatbot.platform.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tuna.chatbot.platform.knowledge.domain.Document;
import com.tuna.chatbot.platform.knowledge.internal.IngestionQueue.DocumentQueued;
import com.tuna.chatbot.platform.shared.config.AppProperties;
import com.tuna.chatbot.platform.shared.tracing.TraceHeaders;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Limit;
import org.springframework.data.redis.connection.stream.StreamInfo.XInfoGroups;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

@SuppressWarnings("unchecked")
class IngestionQueueTest {

    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final StreamOperations<String, Object, Object> streams = mock(StreamOperations.class);
    private final DocumentRepository documents = mock(DocumentRepository.class);
    private final List<Object> published = new ArrayList<>();
    private final ApplicationEventPublisher events = published::add;
    private IngestionQueue queue;

    @BeforeEach
    void setUp() {
        when(redis.opsForStream()).thenReturn((StreamOperations) streams);
        AppProperties properties = new AppProperties(
                null, "k", null, null, "t", null, null, List.of(), true, null, null, Duration.ofMinutes(30), 10, null);
        queue = new IngestionQueue(redis, documents, events, properties, TraceHeaders.noop());
    }

    private static Document document() {
        return new Document(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), "a.md", null, 1, "sha", "key");
    }

    private void groupsReply(List<Object> rawGroups) {
        when(redis.hasKey("ingestion:jobs")).thenReturn(true);
        when(streams.groups("ingestion:jobs")).thenReturn(XInfoGroups.fromList(rawGroups));
    }

    private static List<Object> group(String name, Long lag) {
        List<Object> raw = new ArrayList<>(
                List.of("name", name, "consumers", 1L, "pending", 0L, "last-delivered-id", "0-0", "entries-read", 1L));
        raw.add("lag");
        raw.add(lag);
        return raw;
    }

    @Test
    void defaultsApplyWhenPropertiesMissing() {
        AppProperties properties =
                new AppProperties(null, "k", null, null, "t", null, null, List.of(), true, null, null, null, 10, null);
        assertThat(properties.ingestionStream()).isEqualTo("ingestion:jobs");
        assertThat(properties.ingestionGroup()).isEqualTo("knowledge-engine");
        assertThat(properties.ingestionProcessingTimeout()).isEqualTo(Duration.ofMinutes(30));
    }

    @Test
    void stalledProcessingIsRequeuedConditionallyAndPublishedForAfterCommitEnqueue() {
        Document moved = document();
        Document raced = document(); // engine vừa báo READY giữa lúc đọc và ghi
        Instant now = Instant.parse("2026-12-05T10:00:00Z");
        Instant before = now.minus(Duration.ofMinutes(30));
        when(documents.findByStatusAndUpdatedAtBefore(eq(Document.Status.PROCESSING), eq(before), any(Limit.class)))
                .thenReturn(List.of(moved, raced));
        when(documents.requeueIfStalled(moved.getId(), before, now)).thenReturn(1);
        when(documents.requeueIfStalled(raced.getId(), before, now)).thenReturn(0);

        queue.requeueStalledProcessing(now);

        assertThat(published).containsExactly(new DocumentQueued(moved.getId()));
        verify(streams, never()).add(any());
    }

    @Test
    void lostQueuedDocumentsArePushedWhenWorkersAreCaughtUp() {
        Document stuck = document();
        Instant updatedBefore = stuck.getUpdatedAt();
        when(documents.findByStatusAndUpdatedAtBefore(eq(Document.Status.QUEUED), any(), any(Limit.class)))
                .thenReturn(List.of(stuck));
        groupsReply(List.of(group("knowledge-engine", 0L)));

        queue.requeueLostQueued(Instant.now());

        verify(streams).add(any());
        verify(streams).trim(anyString(), anyLong(), anyBoolean());
        assertThat(stuck.getUpdatedAt()).isAfterOrEqualTo(updatedBefore);
    }

    @Test
    void queuedDocumentsAreNotDuplicatedWhileWorkersHaveBacklog() {
        when(documents.findByStatusAndUpdatedAtBefore(eq(Document.Status.QUEUED), any(), any(Limit.class)))
                .thenReturn(List.of(document()));
        groupsReply(List.of(group("other", 0L), group("knowledge-engine", 7L)));

        queue.requeueLostQueued(Instant.now());

        verify(streams, never()).add(any());
    }

    @Test
    void backlogDetection() {
        when(redis.hasKey("ingestion:jobs")).thenReturn(false);
        assertThat(queue.workersBacklogged()).as("stream mất ⇒ phải đẩy lại").isFalse();

        groupsReply(List.of());
        assertThat(queue.workersBacklogged())
                .as("chưa có group ⇒ worker sẽ đọc từ id 0")
                .isTrue();

        groupsReply(List.of(group("knowledge-engine", null)));
        assertThat(queue.workersBacklogged())
                .as("lag không xác định ⇒ không chặn")
                .isFalse();

        when(redis.hasKey("ingestion:jobs")).thenThrow(new IllegalStateException("redis down"));
        assertThat(queue.workersBacklogged()).isFalse();
    }
}
