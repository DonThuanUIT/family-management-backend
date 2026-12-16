package com.familyfund.core.storage;

import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** Local filesystem storage adapter for dev/demo environments without external object storage. */
@Component
public class LocalFileStorageAdapter implements FileStorage {
    private static final int MAX_READ_BYTES = 10 * 1024 * 1024;
    private final StorageProperties properties;

    public LocalFileStorageAdapter(StorageProperties properties) {
        this.properties = properties;
    }

    @Override
    public String provider() {
        return "LOCAL";
    }

    private Path resolvePath(String bucket, String key) {
        StorageKeys.validate(bucket, key);
        String dir = properties.getLocalDir();
        if (dir == null || dir.isBlank()) {
            throw MediaException.unavailable();
        }
        Path base = Path.of(dir).toAbsolutePath().normalize();
        Path target = base.resolve(bucket).resolve(key).normalize();
        if (!target.startsWith(base)) {
            throw MediaException.invalid("Đường dẫn lưu trữ không hợp lệ");
        }
        return target;
    }

    @Override
    public void put(String bucket, String key, byte[] content, String mimeType) {
        Path target = resolvePath(bucket, key);
        try {
            Files.createDirectories(target.getParent());
            Files.write(target, content, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
        } catch (IOException ex) {
            throw MediaException.unavailable();
        }
    }

    @Override
    public InputStream open(String bucket, String key) {
        Path target = resolvePath(bucket, key);
        if (!Files.isRegularFile(target)) {
            throw MediaException.missing();
        }
        try {
            long size = Files.size(target);
            if (size > MAX_READ_BYTES) {
                throw MediaException.unavailable();
            }
            return new ByteArrayInputStream(Files.readAllBytes(target));
        } catch (IOException ex) {
            throw MediaException.unavailable();
        }
    }

    @Override
    public void delete(String bucket, String key) {
        Path target = resolvePath(bucket, key);
        try {
            Files.deleteIfExists(target);
        } catch (IOException ex) {
            throw MediaException.unavailable();
        }
    }

    @Override
    public boolean exists(String bucket, String key) {
        Path target = resolvePath(bucket, key);
        return Files.isRegularFile(target);
    }
}
