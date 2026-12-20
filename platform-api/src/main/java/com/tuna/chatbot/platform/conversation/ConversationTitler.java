package com.tuna.chatbot.platform.conversation;

import com.tuna.chatbot.platform.conversation.ConversationService.PreparedChat;
import com.tuna.chatbot.platform.engine.EngineClient;
import com.tuna.chatbot.platform.engine.EngineContracts.LlmSpec;
import com.tuna.chatbot.platform.engine.EngineContracts.TitleRequest;
import com.tuna.chatbot.platform.engine.EngineContracts.TitleResult;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

/**
 * CF-18. Sau lượt trả lời đầu tiên của hội thoại mới, nhờ engine đặt tiêu đề ngắn bằng LLM chat của trợ lý. Chạy
 * nền (virtual thread) để không giữ kết nối SSE; lỗi chỉ ghi log — tiêu đề cắt từ câu hỏi vẫn dùng được. Client thấy
 * tiêu đề mới ở lần tải danh sách hội thoại kế tiếp.
 */
@Component
public class ConversationTitler implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(ConversationTitler.class);

    private final EngineClient engine;
    private final ConversationService conversations;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public ConversationTitler(EngineClient engine, ConversationService conversations) {
        this.engine = engine;
        this.conversations = conversations;
    }

    /** {@code answeredByBackup}: câu trả lời do provider dự phòng sinh (CF-13) → đặt tiêu đề bằng chính provider đó. */
    public void titleAsync(PreparedChat chat, String answer, boolean answeredByBackup) {
        executor.execute(() -> title(chat, answer, answeredByBackup));
    }

    void title(PreparedChat chat, String answer, boolean answeredByBackup) {
        String question = chat.request().query();
        LlmSpec llm = answeredByBackup && chat.request().backupLlm() != null
                ? chat.request().backupLlm()
                : chat.request().llm();
        try {
            TitleResult result = engine.generateTitle(new TitleRequest(llm, question, answer));
            if (result != null && result.title() != null && !result.title().isBlank()) {
                conversations.replaceDefaultTitle(chat.conversationId(), question, result.title());
            }
        } catch (RuntimeException e) {
            log.warn("Không sinh được tiêu đề cho hội thoại {}: {}", chat.conversationId(), e.getMessage());
        }
    }

    @Override
    public void destroy() {
        executor.close();
    }
}
