package com.tuna.chatbot.platform.audit;

import java.util.UUID;

/** Người thao tác — truyền tường minh cho luồng chưa có JWT (đăng nhập, đăng ký, chấp nhận lời mời). */
public record AuditActor(UUID userId, String email) {}
