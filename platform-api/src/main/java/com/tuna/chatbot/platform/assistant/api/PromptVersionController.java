package com.tuna.chatbot.platform.assistant.api;

import com.tuna.chatbot.platform.assistant.PromptVersionService;
import com.tuna.chatbot.platform.assistant.PromptVersionService.PromptHistory;
import com.tuna.chatbot.platform.shared.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** CF-37: lịch sử system prompt + thử nghiệm A/B của một trợ lý — OWNER/ADMIN (mặc định của SecurityConfig). */
@Tag(name = "assistants")
@RestController
@RequestMapping("/api/v1/assistants/{assistantId}")
public class PromptVersionController {

    public record ExperimentRequest(
            @NotNull UUID versionId,

            @NotNull
            @Min(value = 1, message = "Tỉ lệ tối thiểu 1%")
            @Max(value = PromptVersionService.MAX_PERCENT, message = "Tỉ lệ tối đa 99%")
            Integer percent) {}

    private final PromptVersionService versions;

    public PromptVersionController(PromptVersionService versions) {
        this.versions = versions;
    }

    @Operation(summary = "Lịch sử system prompt (mới nhất trước) + thử nghiệm đang chạy")
    @GetMapping("/prompt-versions")
    public PromptHistory history(CurrentUser user, @PathVariable UUID assistantId) {
        return versions.history(user.workspaceId(), assistantId);
    }

    @Operation(summary = "Dùng lại một phiên bản cũ")
    @PostMapping("/prompt-versions/{versionId}/restore")
    public PromptHistory restore(CurrentUser user, @PathVariable UUID assistantId, @PathVariable UUID versionId) {
        return versions.restore(user.workspaceId(), assistantId, versionId);
    }

    @Operation(summary = "Bắt đầu / đổi tỉ lệ thử nghiệm A/B (B nhận percent% hội thoại mới)")
    @PutMapping("/experiment")
    public PromptHistory startExperiment(
            CurrentUser user, @PathVariable UUID assistantId, @Valid @RequestBody ExperimentRequest request) {
        return versions.startExperiment(user.workspaceId(), assistantId, request.versionId(), request.percent());
    }

    @Operation(summary = "Kết thúc thử nghiệm: adopt=true ⇒ dùng B; mặc định / false ⇒ giữ A")
    @DeleteMapping("/experiment")
    public PromptHistory endExperiment(
            CurrentUser user, @PathVariable UUID assistantId, @RequestParam(defaultValue = "false") boolean adopt) {
        return versions.endExperiment(user.workspaceId(), assistantId, adopt);
    }
}
