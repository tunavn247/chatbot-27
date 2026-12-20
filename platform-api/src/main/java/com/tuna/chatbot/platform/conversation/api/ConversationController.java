package com.tuna.chatbot.platform.conversation.api;

import com.tuna.chatbot.platform.conversation.ConversationExportService;
import com.tuna.chatbot.platform.conversation.ConversationExportService.ExportedConversation;
import com.tuna.chatbot.platform.conversation.ConversationService;
import com.tuna.chatbot.platform.conversation.ConversationService.ConversationView;
import com.tuna.chatbot.platform.conversation.ConversationService.MessageView;
import com.tuna.chatbot.platform.shared.security.CurrentUser;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "conversations")
@RestController
@RequestMapping("/api/v1")
public class ConversationController {

    public record FeedbackRequest(
            @NotNull @Pattern(regexp = "UP|DOWN") String rating,
            @Size(max = 2000) String comment) {}

    /** CF-14: độ dài (sau khi gộp khoảng trắng) do service kiểm tra — một chỗ duy nhất. */
    public record RenameRequest(@NotNull String title) {}

    private final ConversationService service;
    private final ConversationExportService exports;

    public ConversationController(ConversationService service, ConversationExportService exports) {
        this.service = service;
        this.exports = exports;
    }

    /** {@code q} (CF-14): tìm theo tiêu đề hoặc nội dung tin nhắn, tối đa 200 ký tự. */
    @GetMapping("/conversations")
    public List<ConversationView> list(
            CurrentUser user,
            @RequestParam(required = false) UUID assistantId,
            @RequestParam(required = false) String q) {
        return service.list(user, assistantId, q);
    }

    @PatchMapping("/conversations/{id}")
    public ConversationView rename(CurrentUser user, @PathVariable UUID id, @Valid @RequestBody RenameRequest request) {
        return service.rename(user, id, request.title());
    }

    /** CF-14: tải hội thoại về dạng tệp ({@code format=markdown|json}, {@code tz} = múi giờ IANA, mặc định UTC). */
    @GetMapping("/conversations/{id}/export")
    public ResponseEntity<byte[]> export(
            CurrentUser user,
            @PathVariable UUID id,
            @RequestParam(defaultValue = "markdown") String format,
            @RequestParam(required = false) String tz) {
        ExportedConversation file = exports.export(user, id, format, tz);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(file.contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, file.contentDisposition())
                .body(file.content().getBytes(StandardCharsets.UTF_8));
    }

    @GetMapping("/conversations/{id}/messages")
    public List<MessageView> messages(CurrentUser user, @PathVariable UUID id) {
        return service.messages(user, id);
    }

    @DeleteMapping("/conversations/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(CurrentUser user, @PathVariable UUID id) {
        service.delete(user, id);
    }

    @GetMapping(path = "/messages/{id}/trace", produces = MediaType.APPLICATION_JSON_VALUE)
    public String trace(CurrentUser user, @PathVariable UUID id) {
        return service.trace(user, id);
    }

    @PostMapping("/messages/{id}/feedback")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void feedback(CurrentUser user, @PathVariable UUID id, @Valid @RequestBody FeedbackRequest request) {
        service.rate(user, id, request.rating(), request.comment());
    }
}
