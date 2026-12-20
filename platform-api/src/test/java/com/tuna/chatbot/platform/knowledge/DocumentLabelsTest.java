package com.tuna.chatbot.platform.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tuna.chatbot.platform.shared.error.ApiException;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class DocumentLabelsTest {

    @Test
    void tagsAreTrimmedCollapsedLowercasedAndDeduplicated() {
        assertThat(DocumentLabels.tags(Arrays.asList("  Nhân   Sự ", "nhân sự", null, " ", "AN\tTOÀN")))
                .containsExactly("nhân sự", "an toàn");
        assertThat(DocumentLabels.tags(null)).isEmpty();
    }

    @Test
    void decomposedVietnameseIsNormalisedToNfc() {
        String decomposed = "Quy chế"; // "chế" ở dạng NFD
        assertThat(DocumentLabels.docType(decomposed)).isEqualTo("Quy chế");
        assertThat(DocumentLabels.key(decomposed)).isEqualTo("quy chế");
    }

    @Test
    void docTypesKeepDisplayCaseButDeduplicateCaseInsensitively() {
        assertThat(DocumentLabels.docTypes(List.of("Quy chế", "QUY  CHẾ", "Biểu mẫu")))
                .containsExactly("Quy chế", "Biểu mẫu");
        assertThat(DocumentLabels.docType("   ")).isNull();
    }

    @Test
    void limitsAreEnforcedWithSpecificCodes() {
        assertThatThrownBy(() -> DocumentLabels.tags(
                        IntStream.range(0, 21).mapToObj(i -> "t" + i).toList()))
                .isInstanceOf(ApiException.class)
                .hasFieldOrPropertyWithValue("code", "too_many_tags");
        assertThatThrownBy(() -> DocumentLabels.tags(List.of("a,b")))
                .hasFieldOrPropertyWithValue("code", "invalid_tag");
        assertThatThrownBy(() -> DocumentLabels.tags(List.of("x".repeat(51))))
                .hasFieldOrPropertyWithValue("code", "invalid_tag");
        assertThatThrownBy(() -> DocumentLabels.docType("y".repeat(51)))
                .hasFieldOrPropertyWithValue("code", "invalid_doc_type");
        assertThatThrownBy(() -> DocumentLabels.docTypes(
                        IntStream.range(0, 21).mapToObj(i -> "d" + i).toList()))
                .hasFieldOrPropertyWithValue("code", "too_many_doc_types");
        assertThat(DocumentLabels.tags(List.of("x".repeat(50)))).hasSize(1);
    }
}
