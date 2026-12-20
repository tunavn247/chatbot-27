package com.tuna.chatbot.platform.usage;

import static org.assertj.core.api.Assertions.assertThat;

import com.tuna.chatbot.platform.conversation.ConversationUsageQueries.UsageRow;
import com.tuna.chatbot.platform.usage.UsageService.CostAmount;
import com.tuna.chatbot.platform.usage.UsageTally.Price;
import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.Test;

class UsageTallyTest {

    private static final Map<String, Price> PRICES = Map.of(
            "gpt-x", new Price(new BigDecimal("2.50"), new BigDecimal("10"), "USD"),
            "cheap", new Price(new BigDecimal("0.000001"), new BigDecimal("0.000003"), "USD"),
            "vn-model", new Price(new BigDecimal("2500"), BigDecimal.ZERO, "VND"));

    @Test
    void costIsTokensPerMillionTimesPrice() {
        assertThat(UsageTally.cost(3_000, 1_500, PRICES.get("gpt-x"))).isEqualByComparingTo("0.0225");
        assertThat(UsageTally.cost(1_000_000, 0, PRICES.get("vn-model"))).isEqualByComparingTo("2500");
        assertThat(UsageTally.cost(0, 0, PRICES.get("gpt-x"))).isZero();
    }

    @Test
    void sumsExactlyAndRoundsOnceAtTheEnd() {
        UsageTally tally = new UsageTally();
        // Mỗi dòng = 0.0000004 (< nửa đơn vị làm tròn) — làm tròn từng dòng sẽ ra 0.
        for (int i = 0; i < 10; i++) {
            tally.add(new UsageRow("", "cheap", 1, 100_000, 100_000), PRICES);
        }
        assertThat(tally.costs()).containsExactly(new CostAmount("USD", new BigDecimal("0.000004")));
    }

    @Test
    void groupsByCurrencyAndListsUnpricedModels() {
        UsageTally tally = new UsageTally()
                .add(new UsageRow("", "gpt-x", 2, 3_000, 1_500), PRICES)
                .add(new UsageRow("", "vn-model", 1, 1_000_000, 0), PRICES)
                .add(new UsageRow("", "mystery", 1, 300, 200), PRICES)
                .add(new UsageRow("", null, 1, 0, 0), PRICES) // lỗi trước khi gọi model: không cần giá
                .add(new UsageRow("", null, 1, 5, 0), PRICES);
        assertThat(tally.assistantMessages()).isEqualTo(6);
        assertThat(tally.inputTokens()).isEqualTo(1_003_305);
        assertThat(tally.outputTokens()).isEqualTo(1_700);
        assertThat(tally.costs())
                .containsExactly(
                        new CostAmount("USD", new BigDecimal("0.022500")),
                        new CostAmount("VND", new BigDecimal("2500.000000")));
        assertThat(tally.unpricedModels()).containsExactly(UsageTally.UNKNOWN_MODEL, "mystery");
    }
}
