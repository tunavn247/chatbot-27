package com.tuna.chatbot.platform.widget.api;

import com.tuna.chatbot.platform.shared.security.CurrentUser;
import com.tuna.chatbot.platform.widget.WidgetService;
import com.tuna.chatbot.platform.widget.WidgetService.WidgetCommand;
import com.tuna.chatbot.platform.widget.WidgetService.WidgetView;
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
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** CF-61: quản lý widget nhúng web — chỉ OWNER/ADMIN (mặc định của SecurityConfig). */
@Tag(name = "widgets")
@RestController
@RequestMapping("/api/v1/widgets")
public class WidgetController {

    public record WidgetRequest(
            @NotBlank @Size(max = WidgetService.MAX_NAME_LENGTH)
            String name,

            @NotNull UUID assistantId,

            @NotNull @Size(min = 1, max = WidgetService.MAX_ORIGINS, message = "Cần từ 1 đến 20 origin")
            List<String> allowedOrigins,

            @Size(max = WidgetService.MAX_TITLE_LENGTH) String title,
            @Size(max = WidgetService.MAX_WELCOME_LENGTH) String welcomeMessage,
            String color) {

        WidgetCommand command() {
            return new WidgetCommand(name, assistantId, allowedOrigins, title, welcomeMessage, color);
        }
    }

    private final WidgetService widgets;

    public WidgetController(WidgetService widgets) {
        this.widgets = widgets;
    }

    @Operation(summary = "Danh sách widget nhúng")
    @GetMapping
    public List<WidgetView> list(CurrentUser user) {
        return widgets.list(user.workspaceId());
    }

    @Operation(summary = "Tạo widget nhúng (khoá công khai + origin được phép)")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public WidgetView create(CurrentUser user, @Valid @RequestBody WidgetRequest request) {
        return widgets.create(user.workspaceId(), user.userId(), request.command());
    }

    @Operation(summary = "Sửa widget (origin đổi có hiệu lực ngay)")
    @PutMapping("/{id}")
    public WidgetView update(CurrentUser user, @PathVariable UUID id, @Valid @RequestBody WidgetRequest request) {
        return widgets.update(user.workspaceId(), id, request.command());
    }

    @Operation(summary = "Tắt widget (idempotent, không đảo ngược)")
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void disable(CurrentUser user, @PathVariable UUID id) {
        widgets.disable(user.workspaceId(), id);
    }
}
