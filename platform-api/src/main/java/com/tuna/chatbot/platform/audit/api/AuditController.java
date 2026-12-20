package com.tuna.chatbot.platform.audit.api;

import com.tuna.chatbot.platform.audit.AuditLog;
import com.tuna.chatbot.platform.audit.AuditLog.AuditPage;
import com.tuna.chatbot.platform.shared.security.CurrentUser;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** CF-45: nhật ký thao tác quản trị của workspace hiện tại — chỉ OWNER/ADMIN (mặc định của SecurityConfig). */
@Tag(name = "audit")
@RestController
@RequestMapping("/api/v1/audit-events")
public class AuditController {

    private final AuditLog audit;

    public AuditController(AuditLog audit) {
        this.audit = audit;
    }

    /** {@code category} = phần trước dấu chấm của {@code action}; {@code before} = {@code nextCursor} trang trước. */
    @GetMapping
    public AuditPage list(
            CurrentUser user,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) UUID actorId,
            @RequestParam(required = false) String before,
            @RequestParam(required = false) Integer limit) {
        return audit.list(user.workspaceId(), category, actorId, before, limit);
    }
}
