package com.tuna.chatbot.platform.knowledge.internal;

import com.tuna.chatbot.platform.shared.config.AppProperties;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

/** Lưu trên đĩa cục bộ (mặc định; compose mount volume {@code platform-files}). */
@Component
@ConditionalOnProperty(prefix = "app.storage", name = "type", havingValue = "local", matchIfMissing = true)
public class LocalFileStorage extends StagingFileStorage {

    @Autowired
    public LocalFileStorage(AppProperties properties) {
        this(Path.of(properties.storage().localPath()));
    }

    LocalFileStorage(Path root) {
        super(root);
    }

    @Override
    public void commit(StagedFile staged, String key) {
        try {
            Path target = resolve(key);
            Files.createDirectories(target.getParent());
            Files.move(staged.path(), target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new UncheckedIOException("Không lưu được tệp", e);
        }
    }

    @Override
    public Optional<Resource> open(String key) {
        Path path = resolve(key);
        return Files.isRegularFile(path) ? Optional.of(new FileSystemResource(path)) : Optional.empty();
    }

    @Override
    public void delete(String key) {
        deleteQuietly(resolve(key));
    }

    private Path resolve(String key) {
        Path path = root.resolve(checkKey(key)).normalize();
        if (!path.startsWith(root)) {
            throw new IllegalArgumentException("Storage key không hợp lệ");
        }
        return path;
    }
}
