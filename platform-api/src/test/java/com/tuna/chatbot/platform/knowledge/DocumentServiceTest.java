package com.tuna.chatbot.platform.knowledge;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tuna.chatbot.platform.audit.AuditLog;
import com.tuna.chatbot.platform.engine.EngineClient;
import com.tuna.chatbot.platform.knowledge.DocumentService.ReindexResult;
import com.tuna.chatbot.platform.knowledge.domain.Document;
import com.tuna.chatbot.platform.knowledge.domain.KnowledgeBase;
import com.tuna.chatbot.platform.knowledge.internal.DocumentRepository;
import com.tuna.chatbot.platform.knowledge.internal.FileStorage;
import com.tuna.chatbot.platform.knowledge.internal.IngestionQueue.DocumentQueued;
import com.tuna.chatbot.platform.knowledge.internal.KnowledgeBaseRepository;
import com.tuna.chatbot.platform.provider.ProviderConnectionService;
import com.tuna.chatbot.platform.shared.error.ApiException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

class DocumentServiceTest {

    @Test
    void sanitizeFilenameStripsPathsAndControlCharacters() {
        assertThat(DocumentService.sanitizeFilename("C:\\Users\\a\\Quy chế.pdf"))
                .isEqualTo("Quy chế.pdf");
        assertThat(DocumentService.sanitizeFilename("../../etc/passwd")).isEqualTo("passwd");
        assertThat(DocumentService.sanitizeFilename("a\u0000b\n.txt")).isEqualTo("ab.txt");
        assertThatThrownBy(() -> DocumentService.sanitizeFilename("dir/")).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> DocumentService.sanitizeFilename(null)).isInstanceOf(ApiException.class);
    }

    @Test
    void extensionIsLowercasedAndWhitelisted() {
        assertThat(DocumentService.extension("Report.PDF")).isEqualTo("pdf");
        assertThat(DocumentService.extension("noext")).isEmpty();
        assertThat(DocumentService.ALLOWED_TYPES).containsKeys("pdf", "docx", "xlsx", "txt", "md", "html", "csv");
        assertThat(DocumentService.ALLOWED_TYPES).doesNotContainKeys("exe", "zip", "js");
    }

    private static Document document(UUID ws, UUID kb, Document.Status status) {
        Document d = new Document(UUID.randomUUID(), ws, kb, "a.md", "text/markdown", 1, "sha", "key");
        switch (status) {
            case PROCESSING -> d.markProcessing();
            case READY -> d.markReady(3);
            case FAILED -> d.markFailed("boom");
            case QUEUED -> {}
        }
        return d;
    }

    @Test
    void reindexKnowledgeBaseRequeuesFinishedDocumentsOnly() {
        UUID ws = UUID.randomUUID();
        UUID kb = UUID.randomUUID();
        DocumentRepository documents = mock(DocumentRepository.class);
        KnowledgeBaseRepository knowledgeBases = mock(KnowledgeBaseRepository.class);
        ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
        DocumentService service = new DocumentService(
                documents,
                knowledgeBases,
                mock(FileStorage.class),
                mock(ProviderConnectionService.class),
                mock(EngineClient.class),
                events,
                mock(AuditLog.class));
        Document ready = document(ws, kb, Document.Status.READY);
        Document failed = document(ws, kb, Document.Status.FAILED);
        List<Document> all = List.of(
                ready, failed, document(ws, kb, Document.Status.QUEUED), document(ws, kb, Document.Status.PROCESSING));
        when(knowledgeBases.findForShare(kb, ws)).thenReturn(Optional.of(mock(KnowledgeBase.class)));
        when(documents.findByWorkspaceIdAndKnowledgeBaseId(ws, kb)).thenReturn(all);

        ReindexResult result = service.reindexKnowledgeBase(ws, kb);

        assertThat(result).isEqualTo(new ReindexResult(2, 2));
        assertThat(ready.getStatus()).isEqualTo(Document.Status.QUEUED);
        assertThat(failed.getError()).isNull();
        verify(events).publishEvent(new DocumentQueued(ready.getId()));
        verify(events).publishEvent(new DocumentQueued(failed.getId()));
        verify(events, times(2)).publishEvent(any(Object.class));
    }

    @Test
    void reindexOfForeignKnowledgeBaseIsNotFound() {
        DocumentRepository documents = mock(DocumentRepository.class);
        DocumentService service = new DocumentService(
                documents,
                mock(KnowledgeBaseRepository.class),
                mock(FileStorage.class),
                mock(ProviderConnectionService.class),
                mock(EngineClient.class),
                mock(ApplicationEventPublisher.class),
                mock(AuditLog.class));

        assertThatThrownBy(() -> service.reindexKnowledgeBase(UUID.randomUUID(), UUID.randomUUID()))
                .isInstanceOf(ApiException.class);
        verify(documents, never()).findByWorkspaceIdAndKnowledgeBaseId(any(), any());
    }
}
