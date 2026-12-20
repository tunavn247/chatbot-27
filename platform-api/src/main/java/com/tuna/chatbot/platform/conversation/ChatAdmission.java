package com.tuna.chatbot.platform.conversation;

import java.util.UUID;

/**
 * Điểm chặn trước mỗi lượt chat (SPI): module khác cài đặt để từ chối lượt chat mới mà {@code conversation} không phải
 * phụ thuộc vào họ (vd. CF-16 hạn mức token ở module {@code usage}). Ném {@code ApiException} để từ chối — được gọi
 * <b>trước</b> khi tạo hội thoại hay lưu câu hỏi, nên câu bị từ chối không để lại dữ liệu.
 */
public interface ChatAdmission {

    void admit(UUID workspaceId);
}
