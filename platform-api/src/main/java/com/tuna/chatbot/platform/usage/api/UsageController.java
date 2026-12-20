package com.tuna.chatbot.platform.usage.api;

import com.tuna.chatbot.platform.shared.security.CurrentUser;
import com.tuna.chatbot.platform.usage.TokenQuotaService;
import com.tuna.chatbot.platform.usage.TokenQuotaService.TokenQuota;
import com.tuna.chatbot.platform.usage.UsagePeriod;
import com.tuna.chatbot.platform.usage.UsageService;
import com.tuna.chatbot.platform.usage.UsageService.Breakdown;
import com.tuna.chatbot.platform.usage.UsageService.Daily;
import com.tuna.chatbot.platform.usage.UsageService.PriceCommand;
import com.tuna.chatbot.platform.usage.UsageService.PriceView;
import com.tuna.chatbot.platform.usage.UsageService.Summary;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * CF-15 (FR-53): usage & chi phí của workspace hiện tại — chỉ OWNER/ADMIN (mặc định của SecurityConfig). Query chung:
 * {@code from}, {@code to} (ngày {@code yyyy-MM-dd}, bao gồm, theo {@code tz}), {@code tz} (IANA, mặc định UTC).
 * Tên model đi trong body/query (không lên path) vì có thể chứa {@code /} (vd. {@code openai/gpt-4o-mini}).
 */
@Tag(name = "usage")
@RestController
@RequestMapping("/api/v1/usage")
public class UsageController {

    public record PriceRequest(
            @NotBlank @Size(max = 200) String model,

            @NotNull @DecimalMin("0") @DecimalMax("1000000") @Digits(integer = 7, fraction = 6)
            BigDecimal inputPerMtok,

            @NotNull @DecimalMin("0") @DecimalMax("1000000") @Digits(integer = 7, fraction = 6)
            BigDecimal outputPerMtok,

            @Pattern(regexp = "[A-Z]{3}", message = "Mã tiền tệ gồm 3 chữ in hoa (vd. USD, VND)")
            String currency) {}

    /** CF-16: {@code null} = bỏ hạn mức. */
    public record QuotaRequest(
            @Min(value = 1, message = "Hạn mức tối thiểu 1 token")
            @Max(value = TokenQuotaService.MAX_LIMIT, message = "Hạn mức tối đa 1.000.000.000.000 token")
            Long monthlyTokenLimit) {}

    private final UsageService usage;
    private final TokenQuotaService quotas;

    public UsageController(UsageService usage, TokenQuotaService quotas) {
        this.usage = usage;
        this.quotas = quotas;
    }

    /** CF-16: hạn mức token + số đã dùng của tháng hiện tại (UTC). */
    @GetMapping("/quota")
    public TokenQuota quota(CurrentUser user) {
        return quotas.quota(user.workspaceId());
    }

    @PutMapping("/quota")
    public TokenQuota putQuota(CurrentUser user, @Valid @RequestBody QuotaRequest request) {
        return quotas.setLimit(user.workspaceId(), request.monthlyTokenLimit());
    }

    @GetMapping("/summary")
    public Summary summary(
            CurrentUser user,
            @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE) LocalDate to,
            @RequestParam(required = false) String tz) {
        return usage.summary(user.workspaceId(), UsagePeriod.resolve(from, to, tz, Instant.now()));
    }

    @GetMapping("/daily")
    public Daily daily(
            CurrentUser user,
            @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE) LocalDate to,
            @RequestParam(required = false) String tz) {
        return usage.daily(user.workspaceId(), UsagePeriod.resolve(from, to, tz, Instant.now()));
    }

    /** {@code by} = {@code model} (mặc định) | {@code assistant} | {@code user}; {@code limit} 1–100 (mặc định 20). */
    @GetMapping("/breakdown")
    public Breakdown breakdown(
            CurrentUser user,
            @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE) LocalDate to,
            @RequestParam(required = false) String tz,
            @RequestParam(required = false) String by,
            @RequestParam(required = false) Integer limit) {
        return usage.breakdown(user.workspaceId(), UsagePeriod.resolve(from, to, tz, Instant.now()), by, limit);
    }

    @GetMapping("/prices")
    public List<PriceView> prices(CurrentUser user) {
        return usage.prices(user.workspaceId());
    }

    /** Tạo hoặc cập nhật giá (theo tên model). */
    @PutMapping("/prices")
    public PriceView putPrice(CurrentUser user, @Valid @RequestBody PriceRequest request) {
        return usage.putPrice(
                user.workspaceId(),
                new PriceCommand(request.model(), request.inputPerMtok(), request.outputPerMtok(), request.currency()));
    }

    @DeleteMapping("/prices")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deletePrice(CurrentUser user, @RequestParam(required = false) String model) {
        usage.deletePrice(user.workspaceId(), model);
    }
}
