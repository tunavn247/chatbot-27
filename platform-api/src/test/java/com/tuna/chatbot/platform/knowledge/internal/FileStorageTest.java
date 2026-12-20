package com.tuna.chatbot.platform.knowledge.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tuna.chatbot.platform.knowledge.internal.FileStorage.StagedFile;
import com.tuna.chatbot.platform.shared.config.AppProperties;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

class FileStorageTest {

    private static final String SHA256_ABC = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

    @TempDir
    Path root;

    private static ByteArrayInputStream abc() {
        return new ByteArrayInputStream("abc".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void localStageCommitOpenDelete() throws Exception {
        LocalFileStorage storage = new LocalFileStorage(root);

        StagedFile staged = storage.stage(abc());
        assertThat(staged.sha256()).isEqualTo(SHA256_ABC);
        assertThat(staged.size()).isEqualTo(3);

        storage.commit(staged, "ws/kb/doc");
        assertThat(Files.exists(staged.path())).isFalse();
        try (var in = storage.open("ws/kb/doc").orElseThrow().getInputStream()) {
            assertThat(in.readAllBytes()).isEqualTo("abc".getBytes(StandardCharsets.UTF_8));
        }

        storage.delete("ws/kb/doc");
        assertThat(storage.open("ws/kb/doc")).isEmpty();
        storage.delete("ws/kb/doc"); // idempotent
    }

    @Test
    void keysCannotEscapeTheRoot() {
        LocalFileStorage storage = new LocalFileStorage(root);
        for (String bad : new String[] {"../x", "/etc/passwd", "a/../../x", "a\\b", " "}) {
            assertThatThrownBy(() -> storage.open(bad)).isInstanceOf(IllegalArgumentException.class);
        }
    }

    private static AppProperties.S3 s3Config(String prefix) {
        return new AppProperties.S3("http://minio:9000", null, "docs", "ak", "sk", true, prefix);
    }

    @Test
    void s3CommitUploadsWithPrefixAndRemovesStagedFile() {
        S3Client client = mock(S3Client.class);
        S3FileStorage storage = new S3FileStorage(root, client, s3Config("/tenant-a/"));
        StagedFile staged = storage.stage(abc());

        storage.commit(staged, "ws/kb/doc");

        ArgumentCaptor<PutObjectRequest> put = ArgumentCaptor.forClass(PutObjectRequest.class);
        verify(client).putObject(put.capture(), any(RequestBody.class));
        assertThat(put.getValue().bucket()).isEqualTo("docs");
        assertThat(put.getValue().key()).isEqualTo("tenant-a/ws/kb/doc");
        assertThat(put.getValue().contentLength()).isEqualTo(3);
        assertThat(Files.exists(staged.path())).isFalse();
    }

    @Test
    void s3MissingObjectIsEmptyAndDeleteErrorsAreSwallowed() {
        S3Client client = mock(S3Client.class);
        when(client.getObject(any(GetObjectRequest.class)))
                .thenThrow(NoSuchKeyException.builder().message("nope").build());
        when(client.deleteObject(any(DeleteObjectRequest.class)))
                .thenThrow(NoSuchKeyException.builder().message("nope").build());
        S3FileStorage storage = new S3FileStorage(root, client, s3Config(null));

        assertThat(storage.open("ws/kb/doc")).isEmpty();
        storage.delete("ws/kb/doc");
        assertThat(storage.objectKey("ws/kb/doc")).isEqualTo("ws/kb/doc");
        assertThatThrownBy(() -> storage.objectKey("../x")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void storageConfigValidation() {
        assertThat(new AppProperties.Storage(null, "./data", null).type()).isEqualTo("local");
        assertThatThrownBy(() -> new AppProperties.Storage(
                        "s3", "./data", new AppProperties.S3(null, null, null, null, null, false, null)))
                .hasMessageContaining("bucket");
        assertThatThrownBy(() -> new AppProperties.Storage("gcs", "./data", null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AppProperties.S3(null, null, "b", "ak", null, false, null))
                .hasMessageContaining("secret-key");
        assertThat(new AppProperties.S3(" ", "", "b", "", "", false, "").region())
                .isEqualTo("us-east-1");
    }
}
