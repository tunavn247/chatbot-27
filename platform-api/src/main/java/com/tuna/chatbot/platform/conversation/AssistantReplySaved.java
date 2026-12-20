package com.tuna.chatbot.platform.conversation;

import java.util.UUID;

/**
 * Phát trong transaction lưu câu trả lời của trợ lý (mọi trạng thái). Listener đồng bộ chạy trong cùng transaction —
 * CF-16 dùng để cộng bộ đếm usage theo tháng nguyên tử với tin nhắn. Token không biết ⇒ 0.
 */
public record AssistantReplySaved(UUID workspaceId, UUID messageId, long inputTokens, long outputTokens) {}
