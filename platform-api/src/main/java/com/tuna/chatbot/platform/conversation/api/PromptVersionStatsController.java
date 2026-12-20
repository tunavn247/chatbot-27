package com.tuna.chatbot.platform.conversation.api;

import com.tuna.chatbot.platform.conversation.PromptVersionStats;
import com.tuna.chatbot.platform.conversation.PromptVersionStats.VersionStats;
import com.tuna.chatbot.platform.shared.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** CF-37: so sánh phiên bản prompt (A/B) — OWNER/ADMIN (mặc định của SecurityConfig). */
@Tag(name = "assistants")
@RestController
public class PromptVersionStatsController {

    private final PromptVersionStats stats;

    public PromptVersionStatsController(PromptVersionStats stats) {
        this.stats = stats;
    }

    @Operation(summary = "Thống kê câu trả lời theo phiên bản system prompt")
    @GetMapping("/api/v1/assistants/{assistantId}/prompt-versions/stats")
    public List<VersionStats> stats(CurrentUser user, @PathVariable UUID assistantId) {
        return stats.stats(user.workspaceId(), assistantId);
    }
}
