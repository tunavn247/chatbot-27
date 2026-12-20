package com.tuna.chatbot.platform.usage;

import com.tuna.chatbot.platform.conversation.ConversationUsageQueries.UsageRow;
import com.tuna.chatbot.platform.usage.UsageService.CostAmount;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * CF-15: cộng dồn usage + chi phí của nhiều {@link UsageRow} (một nhóm). Chi phí:
 *
 * <pre>cost = input_tokens / 1 000 000 × input_per_mtok + output_tokens / 1 000 000 × output_per_mtok</pre>
 *
 * cộng chính xác bằng {@link BigDecimal}, chỉ làm tròn khi xuất ({@link #SCALE} chữ số, HALF_UP). Tổng tách theo đơn vị
 * tiền (không quy đổi). Model có token mà chưa có giá ⇒ không tính tiền, ghi vào {@link #unpricedModels()}.
 */
final class UsageTally {

    /** Số chữ số thập phân của số tiền trả về. */
    static final int SCALE = 6;

    /** Tên hiển thị cho tin nhắn không ghi model (lỗi trước khi gọi model). */
    static final String UNKNOWN_MODEL = "(không rõ)";

    /** Giá theo một triệu token. */
    record Price(BigDecimal inputPerMtok, BigDecimal outputPerMtok, String currency) {}

    private long assistantMessages;
    private long inputTokens;
    private long outputTokens;
    private final Map<String, BigDecimal> costs = new TreeMap<>();
    private final Set<String> unpriced = new TreeSet<>();

    /** Chi phí chính xác (chưa làm tròn) của một lượng token theo giá. */
    static BigDecimal cost(long input, long output, Price price) {
        return BigDecimal.valueOf(input)
                .multiply(price.inputPerMtok())
                .add(BigDecimal.valueOf(output).multiply(price.outputPerMtok()))
                .movePointLeft(6);
    }

    static String modelName(String model) {
        return model == null ? UNKNOWN_MODEL : model;
    }

    UsageTally add(UsageRow row, Map<String, Price> prices) {
        assistantMessages += row.assistantMessages();
        inputTokens += row.inputTokens();
        outputTokens += row.outputTokens();
        if (row.inputTokens() == 0 && row.outputTokens() == 0) {
            return this; // không tiêu token ⇒ không cần giá
        }
        Price price = row.model() == null ? null : prices.get(row.model());
        if (price == null) {
            unpriced.add(modelName(row.model()));
        } else {
            costs.merge(price.currency(), cost(row.inputTokens(), row.outputTokens(), price), BigDecimal::add);
        }
        return this;
    }

    long assistantMessages() {
        return assistantMessages;
    }

    long inputTokens() {
        return inputTokens;
    }

    long outputTokens() {
        return outputTokens;
    }

    long totalTokens() {
        return inputTokens + outputTokens;
    }

    /** Theo mã tiền tệ tăng dần, đã làm tròn. */
    List<CostAmount> costs() {
        return costs.entrySet().stream()
                .map(e -> new CostAmount(e.getKey(), e.getValue().setScale(SCALE, RoundingMode.HALF_UP)))
                .toList();
    }

    List<String> unpricedModels() {
        return List.copyOf(unpriced);
    }
}
