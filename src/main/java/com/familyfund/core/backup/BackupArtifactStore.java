package com.familyfund.core.backup;

import com.familyfund.core.backup.AesGcmArchiveCipher.BackupException;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Set;

/**
 * Filesystem store for encrypted archives (US-74).
 *
 * <p>Writes to a temporary file in the same directory and then moves it into place, so a crash mid-write can never
 * leave a truncated archive with a plausible name. On POSIX systems the file is chmod 600 — the archive is
 * encrypted, but there is no reason to make it world-readable as well.</p>
 */
@Component
public class BackupArtifactStore {

    private static final DateTimeFormatter NAME_TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    private final BackupProperties properties;

    public BackupArtifactStore(BackupProperties properties) {
        this.properties = properties;
    }

    /**
     * File name used for both disk and download: {@code familyfund-backup-20261205-020000-<backupId>.ffbk}.
     */
    public String fileName(String backupId, Instant startedAt) {
        return "familyfund-backup-" + NAME_TIMESTAMP.format(startedAt) + "-" + backupId + ".ffbk";
    }

    public Path directory() {
        return Path.of(properties.getDirectory()).toAbsolutePath().normalize();
    }

    /**
     * Persists the encrypted archive and returns its absolute path.
     */
    public Path write(String fileName, byte[] encrypted) {
        Path dir = directory();
        try {
            Files.createDirectories(dir);
            Path target = dir.resolve(fileName).normalize();
            if (!target.startsWith(dir)) {
                throw new BackupException("Đường dẫn tệp sao lưu không hợp lệ: " + fileName);
            }
            Path temp = Files.createTempFile(dir, ".backup-", ".tmp");
            restrictPermissions(temp);
            try (OutputStream out = Files.newOutputStream(temp)) {
                out.write(encrypted);
            }
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            restrictPermissions(target);
            return target;
        } catch (IOException e) {
            throw new BackupException("Không thể ghi tệp sao lưu vào " + dir + ": " + e.getMessage(), e);
        }
    }

    public byte[] read(String absolutePath) {
        Path path = Path.of(absolutePath).toAbsolutePath().normalize();
        if (!path.startsWith(directory())) {
            throw new BackupException("Tệp sao lưu nằm ngoài thư mục cấu hình: " + absolutePath);
        }
        if (!Files.isReadable(path)) {
            throw new BackupException("Tệp sao lưu không còn tồn tại trên đĩa: " + path.getFileName());
        }
        try {
            long size = Files.size(path);
            if (size > properties.getMaxArtifactBytes()) {
                throw new BackupException("Tệp sao lưu vượt quá giới hạn " + properties.getMaxArtifactBytes()
                        + " byte (" + size + " byte)");
            }
            try (InputStream in = Files.newInputStream(path)) {
                return in.readAllBytes();
            }
        } catch (IOException e) {
            throw new BackupException("Không thể đọc tệp sao lưu: " + e.getMessage(), e);
        }
    }

    public boolean delete(String absolutePath) {
        if (absolutePath == null || absolutePath.isBlank()) {
            return false;
        }
        Path path = Path.of(absolutePath).toAbsolutePath().normalize();
        if (!path.startsWith(directory())) {
            throw new BackupException("Tệp sao lưu nằm ngoài thư mục cấu hình: " + absolutePath);
        }
        try {
            return Files.deleteIfExists(path);
        } catch (IOException e) {
            return false;
        }
    }

    public long sizeOf(String absolutePath) {
        if (absolutePath == null || absolutePath.isBlank()) {
            return -1L;
        }
        Path path = Path.of(absolutePath).toAbsolutePath().normalize();
        if (!path.startsWith(directory())) {
            throw new BackupException("Tệp sao lưu nằm ngoài thư mục cấu hình: " + absolutePath);
        }
        try {
            return Files.size(path);
        } catch (IOException e) {
            return -1L;
        }
    }

    private void restrictPermissions(Path path) {
        try {
            Set<PosixFilePermission> ownerOnly = PosixFilePermissions.fromString("rw-------");
            Files.setPosixFilePermissions(path, ownerOnly);
        } catch (UnsupportedOperationException | IOException ignored) {
            // Windows / non-POSIX filesystem: encryption is the protection here, not the mode bits
        }
    }
}