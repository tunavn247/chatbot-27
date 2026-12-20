package com.tuna.chatbot.platform.engine;

import static org.assertj.core.api.Assertions.assertThat;

import com.tuna.chatbot.platform.engine.EngineContracts.ChunkPage;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** CF-41: field quét injection là tuỳ chọn — engine cũ (không gửi) vẫn đọc được. */
class ChunkPageContractTest {

    private final JsonMapper json = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .build();

    private static final String CHUNK =
            "\"ordinal\":0,\"content\":\"x\",\"contextHeader\":\"h\",\"headingPath\":null,\"page\":null,"
                    + "\"tokenCount\":1,\"overlapChars\":0";

    @Test
    void readsInjectionFields() {
        ChunkPage page = json.readValue(
                "{\"total\":1,\"blockedCount\":1,\"chunks\":[{" + CHUNK
                        + ",\"injectionStatus\":\"blocked\",\"injectionRules\":[\"override_instructions\"]}]}",
                ChunkPage.class);
        assertThat(page.blockedCount()).isEqualTo(1);
        assertThat(page.chunks().getFirst().injectionStatus()).isEqualTo("blocked");
        assertThat(page.chunks().getFirst().injectionRules()).containsExactly("override_instructions");
    }

    @Test
    void defaultsWhenEngineDoesNotSendThem() {
        ChunkPage page = json.readValue("{\"total\":1,\"chunks\":[{" + CHUNK + "}]}", ChunkPage.class);
        assertThat(page.blockedCount()).isZero();
        assertThat(page.chunks().getFirst().injectionStatus()).isEqualTo("unscanned");
        assertThat(page.chunks().getFirst().injectionRules()).isEmpty();
    }
}
