package com.tuna.chatbot.platform.engine;

import com.tuna.chatbot.platform.engine.EngineContracts.SseEvent;
import java.util.Optional;

/**
 * Parser SSE theo dòng (WHATWG): gom {@code event:} / {@code data:} đến dòng trống thì phát event.
 * Bỏ qua comment ({@code :}) và field lạ. Không thread-safe — mỗi stream một instance.
 */
public final class SseLineParser {

    private String event;
    private StringBuilder data;

    public Optional<SseEvent> accept(String line) {
        if (line.isEmpty()) {
            return dispatch();
        }
        if (line.startsWith(":")) {
            return Optional.empty();
        }
        int colon = line.indexOf(':');
        String field = colon < 0 ? line : line.substring(0, colon);
        String value = colon < 0 ? "" : line.substring(colon + 1);
        if (value.startsWith(" ")) {
            value = value.substring(1);
        }
        switch (field) {
            case "event" -> event = value;
            case "data" -> {
                if (data == null) {
                    data = new StringBuilder(value);
                } else {
                    data.append('\n').append(value);
                }
            }
            default -> {
                // id, retry, field lạ: không dùng
            }
        }
        return Optional.empty();
    }

    /** Gọi khi stream kết thúc để không mất event cuối thiếu dòng trống. */
    public Optional<SseEvent> finish() {
        return dispatch();
    }

    private Optional<SseEvent> dispatch() {
        if (data == null) {
            event = null;
            return Optional.empty();
        }
        SseEvent result = new SseEvent(event == null ? "message" : event, data.toString());
        event = null;
        data = null;
        return Optional.of(result);
    }
}
