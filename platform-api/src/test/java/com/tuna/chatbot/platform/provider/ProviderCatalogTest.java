package com.tuna.chatbot.platform.provider;

import static org.assertj.core.api.Assertions.assertThat;

import com.tuna.chatbot.platform.engine.EngineContracts.ProviderType;
import com.tuna.chatbot.platform.provider.ProviderCatalog.Preset;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class ProviderCatalogTest {

    private final ProviderCatalog catalog =
            new ProviderCatalog(JsonMapper.builder().build());

    @Test
    void containsTheMainProvidersAndUniqueIds() {
        Set<String> ids = new HashSet<>();
        for (Preset preset : catalog.presets()) {
            assertThat(ids.add(preset.id()))
                    .as("duplicate preset id %s", preset.id())
                    .isTrue();
            assertThat(preset.type()).isNotNull();
            assertThat(preset.name()).isNotBlank();
        }
        assertThat(ids).contains("openai", "anthropic", "deepseek", "gemini", "ollama", "custom", "mock");
    }

    @Test
    void anthropicPresetHasNoEmbeddingCapability() {
        Preset anthropic = catalog.find("anthropic").orElseThrow();
        assertThat(anthropic.type()).isEqualTo(ProviderType.ANTHROPIC);
        assertThat(anthropic.capabilities()).doesNotContain("embedding");
        assertThat(anthropic.embeddingModels()).isEmpty();
    }

    @Test
    void embeddingPresetsDeclareDimensions() {
        catalog.presets()
                .forEach(p -> p.embeddingModels()
                        .forEach(m -> assertThat(m.dimensions())
                                .as("%s/%s", p.id(), m.model())
                                .isPositive()));
    }
}
