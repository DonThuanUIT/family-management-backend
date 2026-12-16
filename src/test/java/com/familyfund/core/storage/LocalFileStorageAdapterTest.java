package com.familyfund.core.storage;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@Tag("unit")
class LocalFileStorageAdapterTest {

    @Test
    void putOpenExistsDeleteRoundTrip(@TempDir Path tempDir) throws Exception {
        StorageProperties props = new StorageProperties();
        props.setProvider("local");
        props.setLocalDir(tempDir.toString());

        LocalFileStorageAdapter adapter = new LocalFileStorageAdapter(props);
        String key = "CLAN_NGUYEN/ADVMX123/" + UUID.randomUUID() + ".png";
        byte[] content = "receipt-image-bytes".getBytes(StandardCharsets.UTF_8);

        assertFalse(adapter.exists("CHUNG_TU_CHI", key));
        adapter.put("CHUNG_TU_CHI", key, content, "image/png");
        assertTrue(adapter.exists("CHUNG_TU_CHI", key));

        try (var in = adapter.open("CHUNG_TU_CHI", key)) {
            assertArrayEquals(content, in.readAllBytes());
        }

        adapter.delete("CHUNG_TU_CHI", key);
        assertFalse(adapter.exists("CHUNG_TU_CHI", key));
        assertThrows(MediaException.class, () -> adapter.open("CHUNG_TU_CHI", key));
    }
}
