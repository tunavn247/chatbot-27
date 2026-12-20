package com.tuna.chatbot.platform.engine;

import com.tuna.chatbot.platform.shared.error.ApiException;
import org.springframework.http.HttpStatus;

/** knowledge-engine không phản hồi hoặc trả lỗi → 502 cho client. */
public class EngineException extends ApiException {

    public EngineException(String code, String message) {
        super(HttpStatus.BAD_GATEWAY, code, message);
    }
}
