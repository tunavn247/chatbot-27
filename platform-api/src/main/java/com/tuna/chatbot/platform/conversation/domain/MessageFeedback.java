package com.tuna.chatbot.platform.conversation.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Đánh giá 👍/👎 của user cho một câu trả lời — dữ liệu cho vòng cải thiện RAG (quality/rag-evaluation.md). */
@Entity
@Table(name = "message_feedback")
public class MessageFeedback {

    @EmbeddedId
    private Key id;

    @Column(name = "workspace_id", nullable = false)
    private UUID workspaceId;

    @Column(nullable = false)
    private String rating;

    private String comment;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected MessageFeedback() {}

    public MessageFeedback(UUID messageId, UUID userId, UUID workspaceId) {
        this.id = new Key(messageId, userId);
        this.workspaceId = workspaceId;
        this.createdAt = Instant.now();
    }

    public void rate(String rating, String comment) {
        this.rating = rating;
        this.comment = comment;
        this.createdAt = Instant.now();
    }

    public Key getId() {
        return id;
    }

    public String getRating() {
        return rating;
    }

    public String getComment() {
        return comment;
    }

    @Embeddable
    public static class Key implements Serializable {

        @Column(name = "message_id")
        private UUID messageId;

        @Column(name = "user_id")
        private UUID userId;

        protected Key() {}

        public Key(UUID messageId, UUID userId) {
            this.messageId = messageId;
            this.userId = userId;
        }

        public UUID messageId() {
            return messageId;
        }

        public UUID userId() {
            return userId;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Key k && Objects.equals(messageId, k.messageId) && Objects.equals(userId, k.userId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(messageId, userId);
        }
    }
}
