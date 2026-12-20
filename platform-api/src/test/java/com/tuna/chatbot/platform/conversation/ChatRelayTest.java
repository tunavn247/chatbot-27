package com.tuna.chatbot.platform.conversation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tuna.chatbot.platform.conversation.ConversationService.ChatOutcome;
import com.tuna.chatbot.platform.conversation.ConversationService.PreparedChat;
import com.tuna.chatbot.platform.conversation.domain.Message;
import com.tuna.chatbot.platform.engine.EngineClient;
import com.tuna.chatbot.platform.engine.EngineContracts.ChatRequest;
import com.tuna.chatbot.platform.engine.EngineContracts.SseEvent;
import com.tuna.chatbot.platform.engine.EngineException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

class ChatRelayTest {

    private final EngineClient engine = mock(EngineClient.class);
    private final ConversationService conversations = mock(ConversationService.class);
    private final ConversationTitler titler = mock(ConversationTitler.class);
    private final ChatRelay relay =
            new ChatRelay(engine, conversations, titler, JsonMapper.builder().build());

    private final UUID conversationId = UUID.randomUUID();
    private final UUID messageId = UUID.randomUUID();
    private final ChatRequest request =
            new ChatRequest(UUID.randomUUID(), UUID.randomUUID(), "q", List.of(), null, null, List.of(), null, null);
    private final PreparedChat chat =
            new PreparedChat(UUID.randomUUID(), conversationId, UUID.randomUUID(), request, true);

    private void engineEmits(SseEvent... events) {
        doAnswer(inv -> {
                    Predicate<SseEvent> listener = inv.getArgument(1);
                    for (SseEvent e : events) {
                        if (!listener.test(e)) {
                            break;
                        }
                    }
                    return null;
                })
                .when(engine)
                .streamChat(eq(request), any());
    }

    @Test
    void relaysEventsAndPersistsAuthoritativeAnswer() {
        when(conversations.saveAssistantMessage(eq(chat), any())).thenReturn(messageId);
        engineEmits(
                new SseEvent("run_started", "{\"runId\":\"r\"}"),
                new SseEvent("sources", "{\"sources\":[{\"index\":1,\"documentName\":\"a.pdf\"}]}"),
                new SseEvent("token", "{\"delta\":\"Xin \"}"),
                new SseEvent("future_event", "{\"x\":1}"),
                new SseEvent("token", "{\"delta\":\"chào [1]\"}"),
                new SseEvent(
                        "done",
                        "{\"status\":\"COMPLETED\",\"answer\":\"Xin chào [1].\",\"citations\":[1],"
                                + "\"usage\":{\"model\":\"m\",\"inputTokens\":10,\"outputTokens\":3},\"latencyMs\":42}"));

        List<SseEvent> sent = new ArrayList<>();
        relay.relay(chat, (event, data) -> sent.add(new SseEvent(event, data)));

        assertThat(sent)
                .extracting(SseEvent::event)
                .containsExactly("conversation", "run_started", "sources", "token", "future_event", "token", "done");
        assertThat(sent.getFirst().data()).contains(conversationId.toString());
        assertThat(sent.getLast().data())
                .contains("\"messageId\":\"" + messageId + "\"")
                .contains("\"conversationId\":\"" + conversationId + "\"")
                .contains("\"answer\":\"Xin chào [1].\"");

        ArgumentCaptor<ChatOutcome> outcome = ArgumentCaptor.forClass(ChatOutcome.class);
        verify(conversations).saveAssistantMessage(eq(chat), outcome.capture());
        assertThat(outcome.getValue().status()).isEqualTo(Message.Status.COMPLETED);
        verify(titler).titleAsync(chat, "Xin chào [1].", false);
        assertThat(outcome.getValue().content()).isEqualTo("Xin chào [1].");
        assertThat(outcome.getValue().sourcesJson()).contains("a.pdf");
        assertThat(outcome.getValue().citationsJson()).isEqualTo("[1]");
        assertThat(outcome.getValue().outputTokens()).isEqualTo(3);
    }

    @Test
    void answerFromBackupProviderIsTitledWithTheBackup() {
        when(conversations.saveAssistantMessage(eq(chat), any())).thenReturn(messageId);
        engineEmits(new SseEvent(
                "done",
                q("{'status':'COMPLETED','answer':'Chào','citations':[],"
                        + "'usage':{'model':'backup-model','provider':'backup','inputTokens':1,'outputTokens':1}}")));

        relay.relay(chat, (event, data) -> {});

        ArgumentCaptor<ChatOutcome> outcome = ArgumentCaptor.forClass(ChatOutcome.class);
        verify(conversations).saveAssistantMessage(eq(chat), outcome.capture());
        assertThat(outcome.getValue().model()).isEqualTo("backup-model");
        verify(titler).titleAsync(chat, "Chào", true);
    }

    /** JSON viết bằng nháy đơn cho dễ đọc. */
    private static String q(String json) {
        return json.replace('\'', '"');
    }

    @Test
    void traceIsPersistedButNotSentToBrowser() {
        when(conversations.saveAssistantMessage(eq(chat), any())).thenReturn(messageId);
        engineEmits(new SseEvent(
                "done",
                q("{'status':'COMPLETED','answer':'ok','trace':{'version':1,'steps':[{'name':'retrieve','ms':12}]}}")));

        List<SseEvent> sent = new ArrayList<>();
        relay.relay(chat, (event, data) -> sent.add(new SseEvent(event, data)));

        assertThat(sent.getLast().data()).doesNotContain("trace").contains(q("'answer':'ok'"));
        ArgumentCaptor<ChatOutcome> outcome = ArgumentCaptor.forClass(ChatOutcome.class);
        verify(conversations).saveAssistantMessage(eq(chat), outcome.capture());
        assertThat(outcome.getValue().traceJson()).isEqualTo(q("{'version':1,'steps':[{'name':'retrieve','ms':12}]}"));
    }

    @Test
    void errorTraceIsPersistedAndStripped() {
        engineEmits(new SseEvent(
                "error", q("{'code':'provider_auth','message':'bad key','trace':{'version':1,'steps':[]}}")));

        List<SseEvent> sent = new ArrayList<>();
        relay.relay(chat, (event, data) -> sent.add(new SseEvent(event, data)));

        assertThat(sent.getLast().event()).isEqualTo("error");
        assertThat(sent.getLast().data()).contains("provider_auth").doesNotContain("trace");
        ArgumentCaptor<ChatOutcome> outcome = ArgumentCaptor.forClass(ChatOutcome.class);
        verify(conversations).saveAssistantMessage(eq(chat), outcome.capture());
        assertThat(outcome.getValue().status()).isEqualTo(Message.Status.FAILED);
        assertThat(outcome.getValue().traceJson()).isEqualTo(q("{'version':1,'steps':[]}"));
    }

    @Test
    void clientDisconnectStopsEngineStreamAndSavesPartialAsCancelled() {
        engineEmits(
                new SseEvent("token", "{\"delta\":\"Một \"}"),
                new SseEvent("token", "{\"delta\":\"hai\"}"),
                new SseEvent("done", "{\"status\":\"COMPLETED\",\"answer\":\"never\"}"));
        int[] calls = {0};

        relay.relay(chat, (event, data) -> {
            if (++calls[0] > 2) {
                throw new IOException("client gone");
            }
        });

        ArgumentCaptor<ChatOutcome> outcome = ArgumentCaptor.forClass(ChatOutcome.class);
        verify(conversations).saveAssistantMessage(eq(chat), outcome.capture());
        assertThat(outcome.getValue().status()).isEqualTo(Message.Status.CANCELLED);
        verifyNoInteractions(titler);
        assertThat(outcome.getValue().content()).isEqualTo("Một hai");
    }

    @Test
    void engineFailureBecomesErrorEventAndFailedMessage() {
        doAnswer(inv -> {
                    throw new EngineException("engine_unavailable", "Không kết nối được");
                })
                .when(engine)
                .streamChat(eq(request), any());

        List<SseEvent> sent = new ArrayList<>();
        relay.relay(chat, (event, data) -> sent.add(new SseEvent(event, data)));

        assertThat(sent).extracting(SseEvent::event).containsExactly("conversation", "error");
        assertThat(sent.getLast().data()).contains("engine_unavailable");
        ArgumentCaptor<ChatOutcome> outcome = ArgumentCaptor.forClass(ChatOutcome.class);
        verify(conversations).saveAssistantMessage(eq(chat), outcome.capture());
        assertThat(outcome.getValue().status()).isEqualTo(Message.Status.FAILED);
    }

    @Test
    void streamEndingWithoutDoneIsReportedAsInterrupted() {
        engineEmits(new SseEvent("token", "{\"delta\":\"nửa\"}"));

        List<SseEvent> sent = new ArrayList<>();
        relay.relay(chat, (event, data) -> sent.add(new SseEvent(event, data)));

        assertThat(sent.getLast().event()).isEqualTo("error");
        assertThat(sent.getLast().data()).contains("stream_interrupted");
    }

    @Test
    void titleIsCollapsedAndTruncated() {
        assertThat(ConversationService.title("  Xin   chào\n bạn ")).isEqualTo("Xin chào bạn");
        assertThat(ConversationService.title("a".repeat(200))).hasSize(80).endsWith("…");
    }
}
