package com.familyfund.core.backup;

import com.familyfund.core.backup.AesGcmArchiveCipher.BackupException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Tag("unit")
class BackupArtifactStoreTest {

    @TempDir
    Path tempDir;

    @TempDir
    Path outsideDir;

    @Test
    @DisplayName("delete and sizeOf reject paths outside the configured backup directory")
    void rejectsPathTraversalOutsideDirectory() throws Exception {
        BackupProperties properties = new BackupProperties();
        properties.setDirectory(tempDir.toString());
        BackupArtifactStore store = new BackupArtifactStore(properties);

        Path outsideFile = Files.writeString(outsideDir.resolve("secret.txt"), "do-not-delete");

        assertThatThrownBy(() -> store.delete(outsideFile.toString()))
                .isInstanceOf(BackupException.class)
                .hasMessageContaining("nằm ngoài thư mục cấu hình");
        assertThatThrownBy(() -> store.sizeOf(outsideFile.toString()))
                .isInstanceOf(BackupException.class)
                .hasMessageContaining("nằm ngoài thư mục cấu hình");
        assertThat(Files.exists(outsideFile)).isTrue();

        assertThat(store.delete(null)).isFalse();
        assertThat(store.delete("   ")).isFalse();
        assertThat(store.sizeOf(null)).isEqualTo(-1L);
    }
}
