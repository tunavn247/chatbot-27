package com.tuna.chatbot.platform.apikey.api;

import com.tuna.chatbot.platform.apikey.ApiKeyService;
import com.tuna.chatbot.platform.apikey.ApiKeyService.ApiKeyView;
import com.tuna.chatbot.platform.apikey.ApiKeyService.CreatedApiKey;
import com.tuna.chatbot.platform.shared.security.CurrentUser;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** CF-60: quản lý khoá API — chỉ OWNER/ADMIN (mặc định của SecurityConfig). */
@Tag(name = "api-keys")
@RestController
@RequestMapping("/api/v1/api-keys")
public class ApiKeyController {

    public record CreateApiKeyRequest(
            @NotBlank @Size(max = ApiKeyService.MAX_NAME_LENGTH)
            String name,

            @NotNull UUID assistantId) {}

    private final ApiKeyService keys;

    public ApiKeyController(ApiKeyService keys) {
        this.keys = keys;
    }

    @Operation(summary = "Danh sách khoá API (không bao giờ chứa bí mật)")
    @GetMapping
    public List<ApiKeyView> list(CurrentUser user) {
        return keys.list(user.workspaceId());
    }

    @Operation(summary = "Tạo khoá API — bí mật chỉ trả trong response này")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public CreatedApiKey create(CurrentUser user, @Valid @RequestBody CreateApiKeyRequest request) {
        return keys.create(user.workspaceId(), user.userId(), request.name(), request.assistantId());
    }

    @Operation(summary = "Thu hồi khoá API (idempotent)")
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(CurrentUser user, @PathVariable UUID id) {
        keys.revoke(user.workspaceId(), id);
    }
}
