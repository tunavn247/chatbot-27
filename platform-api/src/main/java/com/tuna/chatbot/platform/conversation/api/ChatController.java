package com.tuna.chatbot.platform.conversation.api;

import com.tuna.chatbot.platform.conversation.ChatRelay;
import com.tuna.chatbot.platform.conversation.ConversationService;
import com.tuna.chatbot.platform.conversation.ConversationService.PreparedChat;
import com.tuna.chatbot.platform.shared.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@Tag(name = "chat")
@RestController
@RequestMapping("/api/v1/chat")
public class ChatController {

    private static final long STREAM_TIMEOUT_MS = Duration.ofMinutes(10).toMillis();

    public record ChatStreamRequest(
            @NotNull UUID assistantId,
            UUID conversationId,
            @NotBlank @Size(max = 8000) String message) {}

    private final ConversationService conversations;
    private final ChatRelay relay;
    private final ExecutorService executor;

    public ChatController(
            ConversationService conversations,
            ChatRelay relay,
            @Qualifier("streamingExecutor") ExecutorService executor) {
        this.conversations = conversations;
        this.relay = relay;
        this.executor = executor;
    }

    /**
     * Lỗi kiểm tra (trợ lý/hội thoại không tồn tại…) trả problem+json như thường; khi đã bắt đầu stream,
     * mọi lỗi đi qua event {@code error}. Thứ tự event: xem 07-api-contracts.md.
     */
    @Operation(summary = "Chat có trích dẫn tài liệu (Server-Sent Events)")
    @PostMapping(path = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(CurrentUser user, @Valid @RequestBody ChatStreamRequest request) {
        PreparedChat chat =
                conversations.prepare(user, request.assistantId(), request.conversationId(), request.message());
        SseEmitter emitter = new SseEmitter(STREAM_TIMEOUT_MS);
        executor.submit(() -> {
            try {
                relay.relay(
                        chat,
                        (event, data) ->
                                emitter.send(SseEmitter.event().name(event).data(data)));
                emitter.complete();
            } catch (RuntimeException e) {
                emitter.completeWithError(e);
            }
        });
        return emitter;
    }
}
