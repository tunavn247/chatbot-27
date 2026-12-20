package com.tuna.chatbot.platform.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tuna.chatbot.platform.conversation.ConversationService.PreparedChat;
import com.tuna.chatbot.platform.engine.EngineClient;
import com.tuna.chatbot.platform.engine.EngineContracts.ChatRequest;
import com.tuna.chatbot.platform.engine.EngineContracts.LlmSpec;
import com.tuna.chatbot.platform.engine.EngineContracts.TitleRequest;
import com.tuna.chatbot.platform.engine.EngineContracts.TitleResult;
import com.tuna.chatbot.platform.engine.EngineException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ConversationTitlerTest {

    private final EngineClient engine = mock(EngineClient.class);
    private final ConversationService conversations = mock(ConversationService.class);
    private final ConversationTitler titler = new ConversationTitler(engine, conversations);
    private final UUID conversationId = UUID.randomUUID();
    private final PreparedChat chat = new PreparedChat(
            UUID.randomUUID(),
            conversationId,
            UUID.randomUUID(),
            new ChatRequest(
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    "Nghỉ phép mấy ngày?",
                    List.of(),
                    null,
                    null,
                    List.of(),
                    null,
                    null),
            true);

    @Test
    void generatedTitleReplacesDefault() {
        when(engine.generateTitle(any(TitleRequest.class))).thenReturn(new TitleResult("Số ngày nghỉ phép"));

        titler.title(chat, "12 ngày", false);

        verify(conversations).replaceDefaultTitle(conversationId, "Nghỉ phép mấy ngày?", "Số ngày nghỉ phép");
    }

    @Test
    void answerFromBackupIsTitledWithTheBackupLlm() {
        LlmSpec primary = new LlmSpec(null, "primary-model", null, 100, null);
        LlmSpec backup = new LlmSpec(null, "backup-model", null, 100, null);
        PreparedChat withBackup = new PreparedChat(
                UUID.randomUUID(),
                conversationId,
                UUID.randomUUID(),
                new ChatRequest(
                        UUID.randomUUID(),
                        UUID.randomUUID(),
                        "Câu hỏi",
                        List.of(),
                        null,
                        primary,
                        List.of(),
                        null,
                        backup),
                true);
        when(engine.generateTitle(any(TitleRequest.class))).thenReturn(new TitleResult("Tiêu đề"));

        titler.title(withBackup, "Trả lời", true);
        titler.title(withBackup, "Trả lời", false);

        ArgumentCaptor<TitleRequest> sent = ArgumentCaptor.forClass(TitleRequest.class);
        verify(engine, times(2)).generateTitle(sent.capture());
        assertThat(sent.getAllValues())
                .extracting(r -> r.llm().model())
                .containsExactly("backup-model", "primary-model");
    }

    @Test
    void blankTitleOrEngineErrorKeepsDefault() {
        when(engine.generateTitle(any(TitleRequest.class)))
                .thenReturn(new TitleResult(null))
                .thenThrow(new EngineException("engine_error", "down"));

        titler.title(chat, "12 ngày", false);
        titler.title(chat, "12 ngày", false);

        verifyNoInteractions(conversations);
    }
}
