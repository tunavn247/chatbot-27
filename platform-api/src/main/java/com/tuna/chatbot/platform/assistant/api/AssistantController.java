package com.tuna.chatbot.platform.assistant.api;

import com.tuna.chatbot.platform.assistant.AssistantService;
import com.tuna.chatbot.platform.assistant.AssistantService.AssistantCommand;
import com.tuna.chatbot.platform.assistant.AssistantService.AssistantView;
import com.tuna.chatbot.platform.assistant.AssistantService.DocumentFilterSettings;
import com.tuna.chatbot.platform.shared.security.CurrentUser;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "assistants")
@RestController
@RequestMapping("/api/v1/assistants")
public class AssistantController {

    public record AssistantRequest(
            @NotBlank @Size(max = 100) String name,
            @Size(max = 1000) String description,
            @Size(max = 20000) String systemPrompt,
            @NotNull UUID chatConnectionId,
            @NotBlank @Size(max = 200) String chatModel,
            @DecimalMin("0") @DecimalMax("2") BigDecimal temperature,
            @Min(1) @Max(128000) Integer maxTokens,
            @Size(max = 20) String reasoningEffort,
            @Size(max = 20) String answerMode,
            @Size(max = 2000) String fallbackMessage,
            @Size(max = 20) List<UUID> knowledgeBaseIds,
            @Min(1) @Max(20) Integer topK,
            @DecimalMin("0") @DecimalMax("1") BigDecimal scoreThreshold,
            @Min(0) @Max(3) Integer neighborWindow,
            UUID rerankConnectionId,
            @Size(max = 200) String rerankModel,
            UUID backupConnectionId,
            @Size(max = 200) String backupChatModel,
            /* CF-24: null = không lọc */
            @Valid DocumentFilterRequest documentFilter) {

        AssistantCommand toCommand() {
            return new AssistantCommand(
                    name,
                    description,
                    systemPrompt,
                    chatConnectionId,
                    chatModel,
                    temperature,
                    maxTokens,
                    reasoningEffort,
                    answerMode,
                    fallbackMessage,
                    knowledgeBaseIds,
                    topK,
                    scoreThreshold,
                    neighborWindow,
                    rerankConnectionId,
                    rerankModel,
                    backupConnectionId,
                    backupChatModel,
                    documentFilter == null
                            ? null
                            : new DocumentFilterSettings(
                                    documentFilter.tags(), documentFilter.docTypes(), documentFilter.effectiveOnly()));
        }
    }

    /** CF-24: giới hạn chi tiết (≤ 20 phần tử, ≤ 50 ký tự) kiểm tra ở DocumentLabels với mã lỗi riêng. */
    public record DocumentFilterRequest(
            @Size(max = 100) List<@Size(max = 200) String> tags,
            @Size(max = 100) List<@Size(max = 200) String> docTypes,
            Boolean effectiveOnly) {}

    private final AssistantService service;

    public AssistantController(AssistantService service) {
        this.service = service;
    }

    @GetMapping
    public List<AssistantView> list(CurrentUser user) {
        return service.list(user.workspaceId());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AssistantView create(CurrentUser user, @Valid @RequestBody AssistantRequest request) {
        return service.create(user.workspaceId(), request.toCommand());
    }

    @GetMapping("/{id}")
    public AssistantView get(CurrentUser user, @PathVariable UUID id) {
        return service.get(user.workspaceId(), id);
    }

    @PutMapping("/{id}")
    public AssistantView update(CurrentUser user, @PathVariable UUID id, @Valid @RequestBody AssistantRequest request) {
        return service.update(user.workspaceId(), id, request.toCommand());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(CurrentUser user, @PathVariable UUID id) {
        service.delete(user.workspaceId(), id);
    }
}
