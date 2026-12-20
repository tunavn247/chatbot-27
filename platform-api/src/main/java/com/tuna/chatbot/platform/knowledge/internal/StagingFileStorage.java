package com.tuna.chatbot.platform.knowledge.internal;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Phần chung: ghi tệp tạm vào {@code <localPath>/.staging} và tính SHA-256 trong lúc ghi. */
abstract class StagingFileStorage implements FileStorage {

    private static final Logger log = LoggerFactory.getLogger(StagingFileStorage.class);

    protected final Path root;
    private final Path staging;

    protected StagingFileStorage(Path root) {
        this.root = root.toAbsolutePath().normalize();
        this.staging = this.root.resolve(".staging");
        try {
            Files.createDirectories(staging);
        } catch (IOException e) {
            throw new UncheckedIOException("Không tạo được thư mục lưu trữ " + this.root, e);
        }
    }

    @Override
    public StagedFile stage(InputStream in) {
        Path temp = null;
        try {
            temp = Files.createTempFile(staging, "upload-", ".bin");
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long size;
            try (OutputStream out = new DigestOutputStream(Files.newOutputStream(temp), digest)) {
                size = in.transferTo(out);
            }
            return new StagedFile(temp, HexFormat.of().formatHex(digest.digest()), size);
        } catch (IOException e) {
            deleteQuietly(temp);
            throw new UncheckedIOException("Không lưu được tệp tải lên", e);
        } catch (NoSuchAlgorithmException e) {
            deleteQuietly(temp);
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void discard(StagedFile staged) {
        deleteQuietly(staged.path());
    }

    /** Key chỉ được là đường dẫn tương đối gồm các đoạn an toàn (UUID) — chặn path traversal / key lạ trên S3. */
    static String checkKey(String key) {
        if (key == null || key.isBlank() || key.startsWith("/") || key.contains("..") || key.contains("\\")) {
            throw new IllegalArgumentException("Storage key không hợp lệ");
        }
        return key;
    }

    static void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            log.warn("Không xoá được tệp {}: {}", path, e.toString());
        }
    }
}
