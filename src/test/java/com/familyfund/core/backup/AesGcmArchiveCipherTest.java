package com.familyfund.core.backup;

import com.familyfund.core.backup.AesGcmArchiveCipher.BackupException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * US-74: the AES-256-GCM envelope that every backup archive goes through.
 *
 * <p>These tests are the security floor of the feature: a round trip that works, a tampered byte that does not, a
 * wrong key that does not, and a fingerprint that identifies the key without leaking it.</p>
 */
@Tag("unit")
class AesGcmArchiveCipherTest {

    private static final String PASSPHRASE = "correct horse battery staple 0123456789";

    @Test
    @DisplayName("round trip: encrypt then decrypt returns the exact plaintext bytes")
    void roundTrip() {
        AesGcmArchiveCipher cipher = new AesGcmArchiveCipher(PASSPHRASE);
        byte[] plaintext = "{\"tables\":{\"members\":[]}}".getBytes(StandardCharsets.UTF_8);

        byte[] archive = cipher.encrypt(plaintext);

        assertThat(cipher.decrypt(archive)).isEqualTo(plaintext);
    }

    @Test
    @DisplayName("the archive is a self-describing header, not raw ciphertext")
    void writesHeader() {
        byte[] archive = new AesGcmArchiveCipher(PASSPHRASE).encrypt(new byte[]{1, 2, 3});

        assertThat(new String(archive, 0, 4, StandardCharsets.US_ASCII)).isEqualTo("FFBK");
        assertThat(archive[4]).isEqualTo((byte) 0x01);
        assertThat(archive.length).isGreaterThan(4 + 1 + 1 + 4 + 16 + 12 + 4);
    }

    @Test
    @DisplayName("two encryptions of the same plaintext differ: random salt and IV per file")
    void usesFreshSaltAndIv() {
        AesGcmArchiveCipher cipher = new AesGcmArchiveCipher(PASSPHRASE);
        byte[] plaintext = "same payload".getBytes(StandardCharsets.UTF_8);

        Set<String> ciphertexts = new HashSet<>();
        for (int i = 0; i < 5; i++) {
            byte[] archive = cipher.encrypt(plaintext);
            ciphertexts.add(AesGcmArchiveCipher.sha256Hex(archive));
        }

        assertThat(ciphertexts).hasSize(5);
    }

    @Test
    @DisplayName("flipping a ciphertext byte fails authentication instead of returning garbage")
    void rejectsTamperedCiphertext() {
        AesGcmArchiveCipher cipher = new AesGcmArchiveCipher(PASSPHRASE);
        byte[] archive = cipher.encrypt("ledger snapshot".getBytes(StandardCharsets.UTF_8));

        archive[archive.length - 5] ^= 0x01;

        assertThatThrownBy(() -> cipher.decrypt(archive))
                .isInstanceOf(BackupException.class)
                .hasMessageContaining("GCM authentication failed");
    }

    @Test
    @DisplayName("flipping a header byte (the salt) also fails authentication")
    void rejectsTamperedHeader() {
        AesGcmArchiveCipher cipher = new AesGcmArchiveCipher(PASSPHRASE);
        byte[] archive = cipher.encrypt("payload".getBytes(StandardCharsets.UTF_8));

        archive[12] ^= 0x7f;

        assertThatThrownBy(() -> cipher.decrypt(archive)).isInstanceOf(BackupException.class);
    }

    @Test
    @DisplayName("a wrong passphrase cannot decrypt an archive")
    void rejectsWrongPassphrase() {
        byte[] archive = new AesGcmArchiveCipher(PASSPHRASE).encrypt("payload".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> new AesGcmArchiveCipher("another passphrase").decrypt(archive))
                .isInstanceOf(BackupException.class)
                .hasMessageContaining("GCM authentication failed");
    }

    @Test
    @DisplayName("truncated and foreign files are rejected before any decryption is attempted")
    void rejectsBadFiles() {
        AesGcmArchiveCipher cipher = new AesGcmArchiveCipher(PASSPHRASE);

        assertThatThrownBy(() -> cipher.decrypt(new byte[]{1, 2, 3}))
                .isInstanceOf(BackupException.class)
                .hasMessageContaining("rỗng hoặc bị cắt cụt");

        byte[] foreign = new byte[64];
        assertThatThrownBy(() -> cipher.decrypt(foreign))
                .isInstanceOf(BackupException.class)
                .hasMessageContaining("không đúng định dạng");

        byte[] archive = cipher.encrypt("payload".getBytes(StandardCharsets.UTF_8));
        byte[] truncated = java.util.Arrays.copyOf(archive, archive.length - 8);
        assertThatThrownBy(() -> cipher.decrypt(truncated)).isInstanceOf(BackupException.class);
    }

    @Test
    @DisplayName("an unsupported format version is refused explicitly")
    void rejectsUnknownVersion() {
        AesGcmArchiveCipher cipher = new AesGcmArchiveCipher(PASSPHRASE);
        byte[] archive = cipher.encrypt("payload".getBytes(StandardCharsets.UTF_8));

        archive[4] = 0x09;

        assertThatThrownBy(() -> cipher.decrypt(archive))
                .isInstanceOf(BackupException.class)
                .hasMessageContaining("Phiên bản định dạng sao lưu không được hỗ trợ");
    }

    @Test
    @DisplayName("the fingerprint identifies the key, is stable, and never contains the passphrase")
    void fingerprintsTheKey() {
        String first = AesGcmArchiveCipher.fingerprint(PASSPHRASE);
        String second = AesGcmArchiveCipher.fingerprint(PASSPHRASE);
        String other = AesGcmArchiveCipher.fingerprint(PASSPHRASE + "x");

        assertThat(first).isEqualTo(second).matches("^[0-9a-f]{64}$").isNotEqualTo(other);
        assertThat(first).doesNotContain(PASSPHRASE);
        assertThat(new AesGcmArchiveCipher(PASSPHRASE).fingerprint()).isEqualTo(first);
    }

    @Test
    @DisplayName("a blank passphrase is refused at construction time")
    void refusesBlankPassphrase() {
        assertThatThrownBy(() -> new AesGcmArchiveCipher("  "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("sha256Hex is stable and equals the known digest of a known payload")
    void sha256MatchesKnownDigest() {
        assertThat(AesGcmArchiveCipher.sha256Hex("abc".getBytes(StandardCharsets.UTF_8)))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }

    @Test
    @DisplayName("tampering the iterations header field fails authentication")
    void rejectsTamperedIterationsHeader() {
        AesGcmArchiveCipher cipher = new AesGcmArchiveCipher(PASSPHRASE);
        byte[] archive = cipher.encrypt("payload".getBytes(StandardCharsets.UTF_8));
        // change 120_000 -> 120_001 (still within valid range so AAD/key mismatch triggers BackupException)
        archive[9] ^= 0x01;

        assertThatThrownBy(() -> cipher.decrypt(archive))
                .isInstanceOf(BackupException.class);
    }

    @Test
    @DisplayName("out-of-range iterations header values are rejected before key derivation")
    void rejectsOutOfRangeIterations() {
        AesGcmArchiveCipher cipher = new AesGcmArchiveCipher(PASSPHRASE);
        for (int badIterations : new int[]{0, 10, 2_000_000}) {
            byte[] archive = cipher.encrypt("payload".getBytes(StandardCharsets.UTF_8));
            archive[6] = (byte) (badIterations >>> 24);
            archive[7] = (byte) (badIterations >>> 16);
            archive[8] = (byte) (badIterations >>> 8);
            archive[9] = (byte) badIterations;

            assertThatThrownBy(() -> cipher.decrypt(archive))
                    .isInstanceOf(BackupException.class)
                    .hasMessageContaining("Số vòng dẫn xuất khóa không hợp lệ");
        }
    }

    @Test
    @DisplayName("decrypt rejects payloads exceeding the configured plaintext ceiling")
    void rejectsPlaintextExceedingLimit() {
        AesGcmArchiveCipher cipher = new AesGcmArchiveCipher(PASSPHRASE);
        byte[] archive = cipher.encrypt("this payload is longer than 8 bytes".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> cipher.decrypt(archive, 8))
                .isInstanceOf(BackupException.class)
                .hasMessageContaining("vượt quá giới hạn");
    }

    @Test
    @DisplayName("multi-megabyte payloads survive the round trip")
    void handlesLargePayload() {
        AesGcmArchiveCipher cipher = new AesGcmArchiveCipher(PASSPHRASE);
        byte[] plaintext = new byte[4 * 1024 * 1024];
        new java.util.Random(7).nextBytes(plaintext);

        byte[] archive = cipher.encrypt(plaintext);

        assertThat(cipher.decrypt(archive)).isEqualTo(plaintext);
    }
}