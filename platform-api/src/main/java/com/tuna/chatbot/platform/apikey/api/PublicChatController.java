package com.tuna.chatbot.platform.apikey.api;

import com.tuna.chatbot.platform.apikey.ApiKeyService;
import com.tuna.chatbot.platform.conversation.ChatRelay;
import com.tuna.chatbot.platform.conversation.ConversationService;
import com.tuna.chatbot.platform.conversation.ConversationService.ChatCaller;
import com.tuna.chatbot.platform.conversation.ConversationService.PreparedChat;
import com.tuna.chatbot.platform.shared.security.ApiKeyPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * CF-60: API công khai cho tích hợp — xác thực bằng khoá API ({@code Authorization: Bearer tcb_…}), chỉ chat với trợ
 * lý gắn với khoá. Định dạng SSE giống hệt {@code /api/v1/chat/stream}. Không CORS: khoá chỉ dùng phía server.
 */
@Tag(name = "public")
@RestController
@RequestMapping("/api/public/v1")
public class PublicChatController {

    private static final long STREAM_TIMEOUT_MS = Duration.ofMinutes(10).toMillis();

    public record PublicAssistant(UUID id, String name, String description) {}

    public record PublicChatRequest(
            UUID conversationId, @NotBlank @Size(max = 8000) String message) {}

    private final ApiKeyService keys;
    private final ConversationService conversations;
    private final ChatRelay relay;
    private final ExecutorService executor;

    public PublicChatController(
            ApiKeyService keys,
            ConversationService conversations,
            ChatRelay relay,
            @Qualifier("streamingExecutor") ExecutorService executor) {
        this.keys = keys;
        this.conversations = conversations;
        this.relay = relay;
        this.executor = executor;
    }

    @Operation(summary = "Trợ lý gắn với khoá API")
    @GetMapping("/assistant")
    public PublicAssistant assistant(@AuthenticationPrincipal ApiKeyPrincipal key) {
        var assistant = keys.assistant(key.workspaceId(), key.assistantId());
        return new PublicAssistant(assistant.id(), assistant.name(), assistant.description());
    }

    @Operation(summary = "Chat với trợ lý của khoá (Server-Sent Events)")
    @PostMapping(path = "/chat", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chat(
            @AuthenticationPrincipal ApiKeyPrincipal key, @Valid @RequestBody PublicChatRequest request) {
        PreparedChat chat = conversations.prepare(
                ChatCaller.apiKey(key.workspaceId(), key.keyId()),
                key.assistantId(),
                request.conversationId(),
                request.message());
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
