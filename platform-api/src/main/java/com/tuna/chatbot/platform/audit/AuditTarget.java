package com.tuna.chatbot.platform.audit;

import java.util.UUID;

/** Đối tượng bị tác động. {@code label} = tên lúc ghi (đối tượng có thể bị xoá/đổi tên sau đó). */
public record AuditTarget(String type, UUID id, String label) {

    public static AuditTarget of(String type, UUID id, String label) {
        return new AuditTarget(type, id, label);
    }
}
