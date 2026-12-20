package com.tuna.chatbot.platform.knowledge.internal;

import java.io.InputStream;
import java.nio.file.Path;
import java.util.Optional;
import org.springframework.core.io.Resource;

/**
 * Lưu tệp gốc người dùng tải lên. Key chỉ gồm UUID ({@code ws/kb/doc}). Hai bước: {@link #stage} ghi tệp tạm cục bộ
 * và tính SHA-256 (để kiểm tra trùng trước khi lưu), rồi {@link #commit} hoặc {@link #discard}.
 *
 * <p>CF-22: {@code app.storage.type=local} ({@link LocalFileStorage}) hoặc {@code s3} ({@link S3FileStorage} — AWS S3,
 * Cloudflare R2, MinIO).
 */
public interface FileStorage {

    /** Tệp tạm đã ghi xong + SHA-256 + kích thước. */
    record StagedFile(Path path, String sha256, long size) {}

    StagedFile stage(InputStream in);

    void commit(StagedFile staged, String key);

    void discard(StagedFile staged);

    /** Nội dung tệp để stream cho engine; rỗng nếu không còn. */
    Optional<Resource> open(String key);

    /** Xoá tệp; không tồn tại coi như đã xoá. Lỗi chỉ ghi log (không chặn xoá tài liệu). */
    void delete(String key);
}
