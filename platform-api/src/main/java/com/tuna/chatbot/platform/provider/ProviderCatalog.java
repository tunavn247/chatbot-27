package com.tuna.chatbot.platform.provider;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.tuna.chatbot.platform.engine.EngineContracts.ProviderType;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Danh sách preset nhà cung cấp (classpath {@code provider-catalog.json}). */
@Component
public class ProviderCatalog {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record EmbeddingModel(String model, int dimensions) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Preset(
            String id,
            String name,
            ProviderType type,
            String baseUrl,
            boolean requiresApiKey,
            List<String> capabilities,
            List<String> chatModels,
            List<EmbeddingModel> embeddingModels,
            List<String> rerankModels,
            String notes,
            String docsUrl) {

        public Preset {
            capabilities = capabilities == null ? List.of() : List.copyOf(capabilities);
            chatModels = chatModels == null ? List.of() : List.copyOf(chatModels);
            embeddingModels = embeddingModels == null ? List.of() : List.copyOf(embeddingModels);
            rerankModels = rerankModels == null ? List.of() : List.copyOf(rerankModels);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record CatalogFile(List<Preset> presets) {}

    private final List<Preset> presets;

    @Autowired
    public ProviderCatalog(JsonMapper json) {
        this(json, "provider-catalog.json");
    }

    ProviderCatalog(JsonMapper json, String resource) {
        try (InputStream in = new ClassPathResource(resource).getInputStream()) {
            this.presets = List.copyOf(json.readValue(in, CatalogFile.class).presets());
        } catch (IOException e) {
            throw new UncheckedIOException("Không đọc được " + resource, e);
        }
    }

    public List<Preset> presets() {
        return presets;
    }

    public Optional<Preset> find(String id) {
        return presets.stream().filter(p -> p.id().equals(id)).findFirst();
    }
}
