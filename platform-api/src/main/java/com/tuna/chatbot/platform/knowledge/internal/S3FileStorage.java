package com.tuna.chatbot.platform.knowledge.internal;

import com.tuna.chatbot.platform.shared.config.AppProperties;
import java.net.URI;
import java.nio.file.Path;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

/**
 * CF-22: lưu trên S3-compatible (AWS S3, Cloudflare R2, MinIO). Tệp tạm vẫn ghi ở {@code localPath/.staging} để tính
 * SHA-256 và kiểm tra trùng trước khi upload. Bucket phải tạo sẵn; không bật public access.
 */
@Component
@ConditionalOnProperty(prefix = "app.storage", name = "type", havingValue = "s3")
public class S3FileStorage extends StagingFileStorage implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(S3FileStorage.class);

    private final S3Client s3;
    private final String bucket;
    private final String prefix;

    @Autowired
    public S3FileStorage(AppProperties properties) {
        this(
                Path.of(properties.storage().localPath()),
                client(properties.storage().s3()),
                properties.storage().s3());
    }

    S3FileStorage(Path stagingRoot, S3Client s3, AppProperties.S3 config) {
        super(stagingRoot);
        this.s3 = s3;
        this.bucket = config.bucket();
        this.prefix = config.prefix();
    }

    static S3Client client(AppProperties.S3 config) {
        S3ClientBuilder builder = S3Client.builder()
                .region(Region.of(config.region()))
                .forcePathStyle(config.pathStyle())
                .credentialsProvider(
                        config.accessKey() == null
                                ? DefaultCredentialsProvider.builder().build()
                                : StaticCredentialsProvider.create(
                                        AwsBasicCredentials.create(config.accessKey(), config.secretKey())));
        if (config.endpoint() != null) {
            builder.endpointOverride(URI.create(config.endpoint()));
        }
        return builder.build();
    }

    @Override
    public void commit(StagedFile staged, String key) {
        try {
            s3.putObject(
                    PutObjectRequest.builder()
                            .bucket(bucket)
                            .key(objectKey(key))
                            .contentLength(staged.size())
                            .contentType("application/octet-stream")
                            .build(),
                    RequestBody.fromFile(staged.path()));
        } finally {
            discard(staged);
        }
    }

    @Override
    public Optional<Resource> open(String key) {
        try {
            return Optional.of(new InputStreamResource(s3.getObject(GetObjectRequest.builder()
                    .bucket(bucket)
                    .key(objectKey(key))
                    .build())));
        } catch (NoSuchKeyException e) {
            return Optional.empty();
        }
    }

    @Override
    public void delete(String key) {
        try {
            s3.deleteObject(DeleteObjectRequest.builder()
                    .bucket(bucket)
                    .key(objectKey(key))
                    .build());
        } catch (SdkException e) {
            log.warn("Không xoá được object {}: {}", key, e.toString());
        }
    }

    String objectKey(String key) {
        return prefix + checkKey(key);
    }

    @Override
    public void destroy() {
        s3.close();
    }
}
