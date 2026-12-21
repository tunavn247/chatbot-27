package com.tuna.chatbot.platform.widget.api;

import com.tuna.chatbot.platform.conversation.ChatRelay;
import com.tuna.chatbot.platform.conversation.ConversationService;
import com.tuna.chatbot.platform.conversation.ConversationService.ChatCaller;
import com.tuna.chatbot.platform.conversation.ConversationService.PreparedChat;
import com.tuna.chatbot.platform.shared.config.AppProperties;
import com.tuna.chatbot.platform.shared.error.ApiException;
import com.tuna.chatbot.platform.shared.ratelimit.RedisRateLimiter;
import com.tuna.chatbot.platform.widget.WidgetService;
import com.tuna.chatbot.platform.widget.WidgetService.ActiveWidget;
import com.tuna.chatbot.platform.widget.WidgetService.PublicConfig;
import com.tuna.chatbot.platform.widget.internal.WidgetOriginFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * CF-61: API công khai cho widget nhúng. Khoá công khai và origin đã được {@link WidgetOriginFilter} kiểm (CORS theo
 * widget); chat cần token khách ({@code Authorization: Bearer tcbv_…}) từ {@code POST /sessions}. Định dạng SSE giống
 * {@code /api/v1/chat/stream}.
 */
@Tag(name = "public")
@RestController
@RequestMapping("/api/public/v1/widgets/{publicKey}")
public class WidgetPublicController {

    private static final long STREAM_TIMEOUT_MS = Duration.ofMinutes(10).toMillis();
    /** Ngưỡng chat của cả một widget = ngưỡng chat của một người × hệ số này. */
    static final int WIDGET_CHAT_MULTIPLIER = 20;

    public record SessionResponse(String visitorToken) {}

    public record WidgetChatRequest(
            UUID conversationId, @NotBlank @Size(max = 4000) String message) {}

    public record WidgetMessage(
            UUID id,
            String role,
            String content,
            String status,
            List<Object> sources,
            List<Object> citations,
            Instant createdAt) {}

    private final WidgetService widgets;
    private final ConversationService conversations;
    private final ChatRelay relay;
    private final ExecutorService executor;
    private final RedisRateLimiter limiter;
    private final AppProperties.RateLimit limits;

    public WidgetPublicController(
            WidgetService widgets,
            ConversationService conversations,
            ChatRelay relay,
            @Qualifier("streamingExecutor") ExecutorService executor,
            RedisRateLimiter limiter,
            AppProperties properties) {
        this.widgets = widgets;
        this.conversations = conversations;
        this.relay = relay;
        this.executor = executor;
        this.limiter = limiter;
        this.limits = properties.rateLimit();
    }

    @Operation(summary = "Giao diện widget: tiêu đề, lời chào, màu, tên trợ lý")
    @GetMapping("/config")
    public PublicConfig config(
            @PathVariable String publicKey, @RequestAttribute(WidgetOriginFilter.ATTRIBUTE) ActiveWidget widget) {
        return widgets.config(widget);
    }

    @Operation(summary = "Mở phiên khách ẩn danh ⇒ token khách (giới hạn theo IP)")
    @PostMapping("/sessions")
    @ResponseStatus(HttpStatus.CREATED)
    public SessionResponse session(
            @PathVariable String publicKey,
            @RequestAttribute(WidgetOriginFilter.ATTRIBUTE) ActiveWidget widget,
            HttpServletRequest request,
            HttpServletResponse response) {
        limit("widget-session:ip:" + request.getRemoteAddr(), limits.auth(), 1, response);
        return new SessionResponse(widgets.newVisitor(widget));
    }

    @Operation(summary = "Chat với trợ lý của widget (Server-Sent Events)")
    @PostMapping(path = "/chat", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter chat(
            @PathVariable String publicKey,
            @RequestAttribute(WidgetOriginFilter.ATTRIBUTE) ActiveWidget widget,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @Valid @RequestBody WidgetChatRequest body,
            HttpServletResponse response) {
        UUID visitor = widgets.visitor(widget, bearer(authorization));
        limit("widget-chat:visitor:" + visitor, limits.chat(), 1, response);
        limit("widget-chat:widget:" + widget.id(), limits.chat(), WIDGET_CHAT_MULTIPLIER, response);
        PreparedChat chat = conversations.prepare(
                ChatCaller.widgetVisitor(widget.workspaceId(), widget.id(), visitor),
                widget.assistantId(),
                body.conversationId(),
                body.message());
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

    @Operation(summary = "Tin nhắn của một hội thoại của khách (khôi phục khung chat)")
    @GetMapping("/conversations/{conversationId}/messages")
    public List<WidgetMessage> messages(
            @PathVariable String publicKey,
            @PathVariable UUID conversationId,
            @RequestAttribute(WidgetOriginFilter.ATTRIBUTE) ActiveWidget widget,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        UUID visitor = widgets.visitor(widget, bearer(authorization));
        return conversations
                .visitorMessages(ChatCaller.widgetVisitor(widget.workspaceId(), widget.id(), visitor), conversationId)
                .stream()
                .map(m -> new WidgetMessage(
                        m.id(), m.role(), m.content(), m.status(), m.sources(), m.citations(), m.createdAt()))
                .toList();
    }

    private static String bearer(String authorization) {
        return authorization != null && authorization.regionMatches(true, 0, "Bearer ", 0, 7)
                ? authorization.substring(7).strip()
                : null;
    }

    private void limit(String key, AppProperties.RateLimit.Rule rule, int multiplier, HttpServletResponse response) {
        if (!limits.enabled()) {
            return;
        }
        RedisRateLimiter.Decision decision = limiter.acquire(key, rule.limit() * multiplier, rule.window());
        if (!decision.allowed()) {
            long seconds = Math.max(1, (decision.retryAfter().toMillis() + 999) / 1000);
            response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(seconds));
            throw new ApiException(
                    HttpStatus.TOO_MANY_REQUESTS,
                    "rate_limited",
                    "Bạn gửi quá nhanh. Thử lại sau " + seconds + " giây.");
        }
    }
}
