package com.tuna.chatbot.platform.usage;

import com.tuna.chatbot.platform.apikey.ApiKeyService;
import com.tuna.chatbot.platform.assistant.AssistantService;
import com.tuna.chatbot.platform.assistant.AssistantService.AssistantView;
import com.tuna.chatbot.platform.audit.AuditLog;
import com.tuna.chatbot.platform.conversation.ConversationUsageQueries;
import com.tuna.chatbot.platform.conversation.ConversationUsageQueries.UsageGrouping;
import com.tuna.chatbot.platform.conversation.ConversationUsageQueries.UsageRow;
import com.tuna.chatbot.platform.identity.IdentityService;
import com.tuna.chatbot.platform.identity.IdentityService.UserInfo;
import com.tuna.chatbot.platform.shared.error.ApiException;
import com.tuna.chatbot.platform.usage.UsageTally.Price;
import com.tuna.chatbot.platform.usage.domain.ModelPrice;
import com.tuna.chatbot.platform.usage.internal.ModelPriceRepository;
import com.tuna.chatbot.platform.widget.WidgetService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * CF-15 (FR-53): dashboard usage & chi phí của workspace. Usage đọc từ module {@code conversation}
 * ({@link ConversationUsageQueries}); chi phí = token × bảng giá {@code model_prices} do quản trị viên nhập (không
 * hard-code giá nhà cung cấp). Chưa gồm token sinh tiêu đề (CF-18) và embedding — xem {@code plan/tasks/CF-15-*}.
 */
@Service
public class UsageService {

    /** Số dòng giá tối đa của một workspace. */
    static final int MAX_PRICES = 500;

    public static final int DEFAULT_BREAKDOWN_LIMIT = 20;
    public static final int MAX_BREAKDOWN_LIMIT = 100;

    /** Số tiền theo một đơn vị tiền (6 chữ số thập phân). */
    public record CostAmount(String currency, BigDecimal amount) {}

    public record Summary(
            LocalDate from,
            LocalDate to,
            String timeZone,
            long assistantMessages,
            long inputTokens,
            long outputTokens,
            List<CostAmount> costs,
            List<String> unpricedModels) {}

    public record DailyUsage(
            LocalDate date, long assistantMessages, long inputTokens, long outputTokens, List<CostAmount> costs) {}

    public record Daily(LocalDate from, LocalDate to, String timeZone, List<DailyUsage> days) {}

    /** {@code detail}: email khi {@code by=user}, còn lại null. */
    public record BreakdownItem(
            String key,
            String label,
            String detail,
            long assistantMessages,
            long inputTokens,
            long outputTokens,
            List<CostAmount> costs,
            List<String> unpricedModels) {}

    public record Breakdown(String by, LocalDate from, LocalDate to, String timeZone, List<BreakdownItem> items) {}

    public record PriceView(
            String model, BigDecimal inputPerMtok, BigDecimal outputPerMtok, String currency, Instant updatedAt) {}

    public record PriceCommand(String model, BigDecimal inputPerMtok, BigDecimal outputPerMtok, String currency) {}

    /** Chiều phân tích của {@code GET /usage/breakdown}. */
    public enum Dimension {
        MODEL,
        ASSISTANT,
        USER;

        static Dimension parse(String value) {
            if (value == null || value.isBlank()) {
                return MODEL;
            }
            for (Dimension d : values()) {
                if (d.name().equalsIgnoreCase(value.strip())) {
                    return d;
                }
            }
            throw ApiException.badRequest("invalid_breakdown", "Chỉ phân tích theo model, assistant hoặc user");
        }
    }

    private final ConversationUsageQueries usage;
    private final ModelPriceRepository prices;
    private final AssistantService assistants;
    private final IdentityService identity;
    private final AuditLog audit;
    private final ApiKeyService apiKeys;
    private final WidgetService widgets;

    public UsageService(
            ConversationUsageQueries usage,
            ModelPriceRepository prices,
            AssistantService assistants,
            IdentityService identity,
            AuditLog audit,
            ApiKeyService apiKeys,
            WidgetService widgets) {
        this.usage = usage;
        this.prices = prices;
        this.assistants = assistants;
        this.identity = identity;
        this.audit = audit;
        this.apiKeys = apiKeys;
        this.widgets = widgets;
    }

    // ------------------------------------------------------------------ usage

    @Transactional(readOnly = true)
    public Summary summary(UUID workspaceId, UsagePeriod period) {
        Map<String, Price> priceMap = priceMap(workspaceId);
        UsageTally tally = new UsageTally();
        rows(workspaceId, period, UsageGrouping.NONE).forEach(row -> tally.add(row, priceMap));
        return new Summary(
                period.from(),
                period.to(),
                period.zone().getId(),
                tally.assistantMessages(),
                tally.inputTokens(),
                tally.outputTokens(),
                tally.costs(),
                tally.unpricedModels());
    }

    @Transactional(readOnly = true)
    public Daily daily(UUID workspaceId, UsagePeriod period) {
        Map<String, Price> priceMap = priceMap(workspaceId);
        Map<String, UsageTally> byDay = new LinkedHashMap<>();
        period.dates().forEach(d -> byDay.put(d.toString(), new UsageTally()));
        for (UsageRow row : rows(workspaceId, period, UsageGrouping.DAY)) {
            UsageTally tally = byDay.get(row.key());
            if (tally != null) { // luôn có — khoảng truy vấn trùng khoảng ngày
                tally.add(row, priceMap);
            }
        }
        List<DailyUsage> days = byDay.entrySet().stream()
                .map(e -> new DailyUsage(
                        LocalDate.parse(e.getKey()),
                        e.getValue().assistantMessages(),
                        e.getValue().inputTokens(),
                        e.getValue().outputTokens(),
                        e.getValue().costs()))
                .toList();
        return new Daily(period.from(), period.to(), period.zone().getId(), days);
    }

    /**
     * @param by {@code model} (mặc định) | {@code assistant} | {@code user}
     * @param limit 1–{@value #MAX_BREAKDOWN_LIMIT}, null → {@value #DEFAULT_BREAKDOWN_LIMIT}
     */
    @Transactional(readOnly = true)
    public Breakdown breakdown(UUID workspaceId, UsagePeriod period, String by, Integer limit) {
        Dimension dimension = Dimension.parse(by);
        int max = limit == null ? DEFAULT_BREAKDOWN_LIMIT : limit;
        if (max < 1 || max > MAX_BREAKDOWN_LIMIT) {
            throw ApiException.badRequest("invalid_limit", "limit phải từ 1 đến " + MAX_BREAKDOWN_LIMIT);
        }
        Map<String, Price> priceMap = priceMap(workspaceId);
        UsageGrouping grouping = switch (dimension) {
            case MODEL -> UsageGrouping.NONE;
            case ASSISTANT -> UsageGrouping.ASSISTANT;
            case USER -> UsageGrouping.USER;
        };
        Map<String, UsageTally> groups = new LinkedHashMap<>();
        for (UsageRow row : rows(workspaceId, period, grouping)) {
            String key = dimension == Dimension.MODEL ? UsageTally.modelName(row.model()) : row.key();
            groups.computeIfAbsent(key, k -> new UsageTally()).add(row, priceMap);
        }
        Function<String, String[]> labels = labeler(workspaceId, dimension, groups.keySet());
        List<BreakdownItem> items = groups.entrySet().stream()
                .map(e -> {
                    UsageTally t = e.getValue();
                    String[] label = labels.apply(e.getKey());
                    return new BreakdownItem(
                            e.getKey(),
                            label[0],
                            label[1],
                            t.assistantMessages(),
                            t.inputTokens(),
                            t.outputTokens(),
                            t.costs(),
                            t.unpricedModels());
                })
                .sorted(Comparator.comparingLong((BreakdownItem i) -> i.inputTokens() + i.outputTokens())
                        .reversed()
                        .thenComparing(Comparator.comparingLong(BreakdownItem::assistantMessages)
                                .reversed())
                        .thenComparing(BreakdownItem::label))
                .limit(max)
                .toList();
        return new Breakdown(
                dimension.name().toLowerCase(Locale.ROOT),
                period.from(),
                period.to(),
                period.zone().getId(),
                items);
    }

    private List<UsageRow> rows(UUID workspaceId, UsagePeriod period, UsageGrouping grouping) {
        return usage.aggregate(workspaceId, period.start(), period.endExclusive(), grouping, period.zone());
    }

    private static final String API_KEY_PREFIX = "api-key:";
    private static final String WIDGET_PREFIX = "widget:";

    /** key → {label, detail}. Id trợ lý/người dùng lấy từ hội thoại của chính workspace. */
    private Function<String, String[]> labeler(UUID workspaceId, Dimension dimension, Set<String> keys) {
        return switch (dimension) {
            case MODEL -> key -> new String[] {key, null};
            case ASSISTANT -> {
                Map<String, String> names = assistants.list(workspaceId).stream()
                        .collect(Collectors.toMap(a -> a.id().toString(), AssistantView::name));
                yield key -> new String[] {names.getOrDefault(key, "Trợ lý đã xoá"), null};
            }
            case USER -> {
                // CF-60: hội thoại qua khoá API có key "api-key:<id>" (xem ConversationUsageQueries.USER).
                Map<UUID, UserInfo> users = identity.users(keys.stream()
                        .filter(k -> !k.startsWith(API_KEY_PREFIX) && !k.startsWith(WIDGET_PREFIX))
                        .map(UUID::fromString)
                        .toList());
                Map<UUID, String> keyNames = apiKeys.names(
                        workspaceId,
                        keys.stream()
                                .filter(k -> k.startsWith(API_KEY_PREFIX))
                                .map(k -> UUID.fromString(k.substring(API_KEY_PREFIX.length())))
                                .toList());
                // CF-61: hội thoại của khách widget gộp theo widget ("widget:<id>").
                Map<UUID, String> widgetNames = widgets.names(
                        workspaceId,
                        keys.stream()
                                .filter(k -> k.startsWith(WIDGET_PREFIX))
                                .map(k -> UUID.fromString(k.substring(WIDGET_PREFIX.length())))
                                .toList());
                yield key -> {
                    if (key.startsWith(WIDGET_PREFIX)) {
                        String name = widgetNames.get(UUID.fromString(key.substring(WIDGET_PREFIX.length())));
                        return new String[] {"Widget · " + (name == null ? "widget đã xoá" : name), "Widget nhúng web"};
                    }
                    if (key.startsWith(API_KEY_PREFIX)) {
                        String name = keyNames.get(UUID.fromString(key.substring(API_KEY_PREFIX.length())));
                        return new String[] {"API · " + (name == null ? "khoá đã xoá" : name), "Khoá API"};
                    }
                    UserInfo user = users.get(UUID.fromString(key));
                    return user == null
                            ? new String[] {"Người dùng đã xoá", null}
                            : new String[] {user.displayName(), user.email()};
                };
            }
        };
    }

    // ------------------------------------------------------------------ bảng giá

    @Transactional(readOnly = true)
    public List<PriceView> prices(UUID workspaceId) {
        return prices.findByWorkspaceIdOrderByModelAsc(workspaceId).stream()
                .map(UsageService::view)
                .toList();
    }

    /** Tạo hoặc cập nhật giá của một model (khớp theo tên chính xác sau khi bỏ khoảng trắng hai đầu). */
    @Transactional
    public PriceView putPrice(UUID workspaceId, PriceCommand command) {
        String model = command.model().strip();
        if (model.isEmpty() || model.length() > 200) {
            throw ApiException.badRequest("invalid_model", "Tên model phải từ 1 đến 200 ký tự");
        }
        String currency = command.currency() == null || command.currency().isBlank()
                ? "USD"
                : command.currency().strip();
        ModelPrice price = prices.findByWorkspaceIdAndModel(workspaceId, model).orElse(null);
        if (price == null) {
            if (prices.countByWorkspaceId(workspaceId) >= MAX_PRICES) {
                throw ApiException.badRequest(
                        "price_limit_reached", "Mỗi workspace tối đa " + MAX_PRICES + " dòng giá");
            }
            price = new ModelPrice(workspaceId, model);
        }
        // Cùng scale với cột NUMERIC(13, 6) → response PUT giống hệt GET.
        price.update(
                command.inputPerMtok().setScale(UsageTally.SCALE, RoundingMode.HALF_UP),
                command.outputPerMtok().setScale(UsageTally.SCALE, RoundingMode.HALF_UP),
                currency);
        PriceView view = view(prices.saveAndFlush(price));
        // CF-45: model nằm trong details (không phải id) — giá là dữ liệu cấu hình, không nhạy cảm.
        audit.record(
                workspaceId,
                "usage.price_set",
                null,
                Map.of(
                        "model", view.model(),
                        "inputPerMtok", view.inputPerMtok().toPlainString(),
                        "outputPerMtok", view.outputPerMtok().toPlainString(),
                        "currency", view.currency()));
        return view;
    }

    @Transactional
    public void deletePrice(UUID workspaceId, String model) {
        if (model == null || model.isBlank()) {
            throw ApiException.badRequest("invalid_model", "Thiếu tên model");
        }
        ModelPrice price = prices.findByWorkspaceIdAndModel(workspaceId, model.strip())
                .orElseThrow(() -> ApiException.notFound("giá của model"));
        audit.record(workspaceId, "usage.price_deleted", null, Map.of("model", price.getModel()));
        prices.delete(price);
    }

    private Map<String, Price> priceMap(UUID workspaceId) {
        return prices.findByWorkspaceIdOrderByModelAsc(workspaceId).stream()
                .collect(Collectors.toMap(
                        ModelPrice::getModel,
                        p -> new Price(p.getInputPerMtok(), p.getOutputPerMtok(), p.getCurrency())));
    }

    private static PriceView view(ModelPrice p) {
        return new PriceView(
                p.getModel(), p.getInputPerMtok(), p.getOutputPerMtok(), p.getCurrency(), p.getUpdatedAt());
    }
}
