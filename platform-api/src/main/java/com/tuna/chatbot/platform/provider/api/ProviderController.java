package com.tuna.chatbot.platform.provider.api;

import com.tuna.chatbot.platform.engine.EngineContracts.ProviderTestResult;
import com.tuna.chatbot.platform.engine.EngineContracts.ProviderType;
import com.tuna.chatbot.platform.provider.ProviderCatalog;
import com.tuna.chatbot.platform.provider.ProviderCatalog.Preset;
import com.tuna.chatbot.platform.provider.ProviderConnectionService;
import com.tuna.chatbot.platform.provider.ProviderConnectionService.ConnectionCommand;
import com.tuna.chatbot.platform.provider.ProviderConnectionService.ConnectionView;
import com.tuna.chatbot.platform.shared.security.CurrentUser;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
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

@Tag(name = "providers")
@RestController
@RequestMapping("/api/v1")
public class ProviderController {

    public record ConnectionRequest(
            @NotBlank @Size(max = 100) String name,
            @Size(max = 50) String preset,
            @NotNull ProviderType type,
            @Size(max = 500) String baseUrl,
            @Size(max = 4096) String apiKey,
            Boolean clearApiKey,
            @Size(max = 200) String defaultChatModel,
            @Size(max = 200) String defaultEmbeddingModel,
            Map<String, String> extraHeaders) {

        ConnectionCommand toCommand() {
            return new ConnectionCommand(
                    name,
                    preset,
                    type,
                    baseUrl,
                    apiKey,
                    Boolean.TRUE.equals(clearApiKey),
                    defaultChatModel,
                    defaultEmbeddingModel,
                    extraHeaders);
        }
    }

    public record TestRequest(
            @NotBlank String kind,
            @NotBlank @Size(max = 200) String model,
            @Min(1) @Max(16384) Integer dimensions) {}

    public record ModelsResponse(List<String> models) {}

    public record CatalogResponse(List<Preset> presets) {}

    private final ProviderConnectionService service;
    private final ProviderCatalog catalog;

    public ProviderController(ProviderConnectionService service, ProviderCatalog catalog) {
        this.service = service;
        this.catalog = catalog;
    }

    @GetMapping("/provider-catalog")
    public CatalogResponse catalog() {
        return new CatalogResponse(catalog.presets());
    }

    @GetMapping("/provider-connections")
    public List<ConnectionView> list(CurrentUser user) {
        return service.list(user.workspaceId());
    }

    @PostMapping("/provider-connections")
    @ResponseStatus(HttpStatus.CREATED)
    public ConnectionView create(CurrentUser user, @Valid @RequestBody ConnectionRequest request) {
        return service.create(user.workspaceId(), request.toCommand());
    }

    @GetMapping("/provider-connections/{id}")
    public ConnectionView get(CurrentUser user, @PathVariable UUID id) {
        return service.get(user.workspaceId(), id);
    }

    @PutMapping("/provider-connections/{id}")
    public ConnectionView update(
            CurrentUser user, @PathVariable UUID id, @Valid @RequestBody ConnectionRequest request) {
        return service.update(user.workspaceId(), id, request.toCommand());
    }

    @DeleteMapping("/provider-connections/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(CurrentUser user, @PathVariable UUID id) {
        service.delete(user.workspaceId(), id);
    }

    @PostMapping("/provider-connections/{id}/test")
    public ProviderTestResult test(CurrentUser user, @PathVariable UUID id, @Valid @RequestBody TestRequest request) {
        return service.test(user.workspaceId(), id, request.kind(), request.model(), request.dimensions());
    }

    @GetMapping("/provider-connections/{id}/models")
    public ModelsResponse models(CurrentUser user, @PathVariable UUID id) {
        return new ModelsResponse(service.models(user.workspaceId(), id));
    }
}
