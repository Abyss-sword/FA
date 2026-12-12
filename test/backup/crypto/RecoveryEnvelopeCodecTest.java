package application.backup.crypto;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class RecoveryEnvelopeCodecTest {

    private final List<Path> directories = new ArrayList<>();

    @AfterEach
    void cleanup() {
        directories.forEach(TestSupport::deleteRecursively);
        directories.clear();
    }

    private Path newRoot() {
        Path directory = TestSupport.newDirectory("envelope");
        directories.add(directory);
        return directory;
    }

    private static KeyEnvelope tampered(KeyEnvelope envelope,
            Consumer<Map<String, Object>> mutation) {
        Map<String, Object> json = new LinkedHashMap<>(envelope.toJsonMap());
        mutation.accept(json);
        return KeyEnvelope.fromJson(json);
    }

    @Test
    @DisplayName("wrap/unwrap 往返：AAD 精确重建、字段完整、明文密钥不进入信封字符串")
    void roundTrip() {
        BackupKeyBundle bundle = TestSupport.bundle("workspace-A", 1, 1, 2);
        RecoveryCredential credential = RecoveryCredential.generate();
        KeyEnvelope envelope = RecoveryEnvelopeCodec.wrap(credential, bundle, "laptop");

        assertEquals(KeyEnvelope.TYPE_RECOVERY, envelope.envelopeType());
        assertEquals(KeyEnvelope.KDF_PBKDF2_HMAC_SHA256, envelope.kdf());
        assertEquals(KeyEnvelope.CIPHER_AES_256_GCM, envelope.cipher());
        assertEquals(RecoveryEnvelopeCodec.PBKDF2_ITERATIONS, envelope.iterations());
        assertEquals("workspace-A", envelope.workspaceId());
        assertEquals(1, envelope.keyVersion());
        assertEquals("laptop", envelope.label());
        assertEquals(16, Base64.getDecoder().decode(envelope.saltBase64()).length);
        assertEquals(12, Base64.getDecoder().decode(envelope.nonceBase64()).length);
        assertTrue(Base64.getDecoder().decode(envelope.ciphertextBase64()).length > 16);

        byte[] aad = Base64.getDecoder().decode(envelope.aadBase64());
        String expectedAad = "FA-BACKUP-ENVELOPE/1|workspace-A|1|" + envelope.envelopeId()
                + "|PBKDF2-HMAC-SHA256|210000|" + envelope.saltBase64();
        assertArrayEquals(expectedAad.getBytes(StandardCharsets.UTF_8), aad);

        String jsonText = envelope.toJsonMap().toString();
        assertFalse(jsonText.contains(Base64.getEncoder().encodeToString(bundle.copyWmk())),
                "WMK 不得出现在信封");
        assertFalse(jsonText.contains(Base64.getEncoder().encodeToString(bundle.copyDek())),
                "DEK 不得出现在信封");
        assertFalse(envelope.toString().contains(envelope.ciphertextBase64()),
                "toString 不得输出密文");

        BackupKeyBundle recovered = RecoveryEnvelopeCodec.unwrap(envelope, credential,
                "workspace-A", 1);
        assertArrayEquals(bundle.copyWmk(), recovered.copyWmk());
        assertArrayEquals(bundle.copyDek(), recovered.copyDek());
        assertEquals("workspace-A", recovered.workspaceId());
        assertEquals(1, recovered.keyVersion());
        assertEquals(envelope.createdAt(), recovered.createdAt());
    }

    @Test
    @DisplayName("错误恢复凭据/非本信封凭据：WRONG_RECOVERY_CREDENTIAL")
    void wrongCredentialRejected() {
        BackupKeyBundle bundle = TestSupport.bundle("workspace-A", 1, 3, 4);
        RecoveryCredential credential = RecoveryCredential.generate();
        KeyEnvelope envelope = RecoveryEnvelopeCodec.wrap(credential, bundle, "");
        TestSupport.assertCode(BackupCryptoException.Code.WRONG_RECOVERY_CREDENTIAL,
                () -> RecoveryEnvelopeCodec.unwrap(envelope, RecoveryCredential.generate(),
                        "workspace-A", 1));
    }

    @Test
    @DisplayName("同一密钥束两次 wrap：salt/nonce/密文都不同且都可解")
    void wrapsAreRandomized() {
        BackupKeyBundle bundle = TestSupport.bundle("workspace-A", 1, 5, 6);
        RecoveryCredential credential = RecoveryCredential.generate();
        KeyEnvelope first = RecoveryEnvelopeCodec.wrap(credential, bundle, "a");
        KeyEnvelope second = RecoveryEnvelopeCodec.wrap(credential, bundle, "a");
        assertNotEquals(first.saltBase64(), second.saltBase64());
        assertNotEquals(first.nonceBase64(), second.nonceBase64());
        assertNotEquals(first.ciphertextBase64(), second.ciphertextBase64());
        assertNotEquals(first.envelopeId(), second.envelopeId());
        assertArrayEquals(bundle.copyDek(), RecoveryEnvelopeCodec.unwrap(first, credential,
                "workspace-A", 1).copyDek());
        assertArrayEquals(bundle.copyDek(), RecoveryEnvelopeCodec.unwrap(second, credential,
                "workspace-A", 1).copyDek());
    }

    @Test
    @DisplayName("字段篡改：workspaceId/keyVersion/salt/nonce/aad/ciphertext/envelopeId 都拒绝")
    void tamperedFieldsRejected() {
        BackupKeyBundle bundle = TestSupport.bundle("workspace-A", 1, 7, 8);
        RecoveryCredential credential = RecoveryCredential.generate();
        KeyEnvelope envelope = RecoveryEnvelopeCodec.wrap(credential, bundle, "tamper");

        KeyEnvelope wrongWorkspace = tampered(envelope,
                json -> json.put("workspaceId", "workspace-B"));
        TestSupport.assertCode(BackupCryptoException.Code.CORRUPT_CONTAINER,
                () -> RecoveryEnvelopeCodec.unwrap(wrongWorkspace, credential,
                        "workspace-A", 1));

        KeyEnvelope wrongVersion = tampered(envelope,
                json -> json.put("keyVersion", 2));
        TestSupport.assertCode(BackupCryptoException.Code.WRONG_KEY,
                () -> RecoveryEnvelopeCodec.unwrap(wrongVersion, credential,
                        "workspace-A", 1));

        KeyEnvelope wrongSalt = tampered(envelope,
                json -> json.put("saltBase64",
                        TestSupport.tamperBase64(envelope.saltBase64())));
        TestSupport.assertCode(BackupCryptoException.Code.CORRUPT_CONTAINER,
                () -> RecoveryEnvelopeCodec.unwrap(wrongSalt, credential,
                        "workspace-A", 1));

        KeyEnvelope wrongNonce = tampered(envelope,
                json -> json.put("nonceBase64",
                        TestSupport.tamperBase64(envelope.nonceBase64())));
        TestSupport.assertCode(BackupCryptoException.Code.WRONG_RECOVERY_CREDENTIAL,
                () -> RecoveryEnvelopeCodec.unwrap(wrongNonce, credential,
                        "workspace-A", 1));

        KeyEnvelope wrongAad = tampered(envelope,
                json -> json.put("aadBase64",
                        TestSupport.tamperBase64(envelope.aadBase64())));
        TestSupport.assertCode(BackupCryptoException.Code.CORRUPT_CONTAINER,
                () -> RecoveryEnvelopeCodec.unwrap(wrongAad, credential,
                        "workspace-A", 1));

        KeyEnvelope wrongCiphertext = tampered(envelope,
                json -> json.put("ciphertextBase64",
                        TestSupport.tamperBase64(envelope.ciphertextBase64())));
        TestSupport.assertCode(BackupCryptoException.Code.WRONG_RECOVERY_CREDENTIAL,
                () -> RecoveryEnvelopeCodec.unwrap(wrongCiphertext, credential,
                        "workspace-A", 1));

        KeyEnvelope wrongId = tampered(envelope,
                json -> json.put("envelopeId", "00000000-0000-0000-0000-000000000000"));
        TestSupport.assertCode(BackupCryptoException.Code.CORRUPT_CONTAINER,
                () -> RecoveryEnvelopeCodec.unwrap(wrongId, credential,
                        "workspace-A", 1));
    }

    @Test
    @DisplayName("信封字段范围/未知字段/非法 Base64 在 fromJson 严格拒绝")
    void invalidEnvelopeFieldsRejected() {
        BackupKeyBundle bundle = TestSupport.bundle("workspace-A", 1, 9, 10);
        RecoveryCredential credential = RecoveryCredential.generate();
        KeyEnvelope envelope = RecoveryEnvelopeCodec.wrap(credential, bundle, "");

        TestSupport.assertCode(BackupCryptoException.Code.UNSUPPORTED_VERSION,
                () -> tampered(envelope, json -> json.put("envelopeType", "OTHER")));
        TestSupport.assertCode(BackupCryptoException.Code.UNSUPPORTED_VERSION,
                () -> tampered(envelope, json -> json.put("kdf", "scrypt")));
        TestSupport.assertCode(BackupCryptoException.Code.UNSUPPORTED_VERSION,
                () -> tampered(envelope, json -> json.put("cipher", "AES-128-CBC")));
        TestSupport.assertCode(BackupCryptoException.Code.CORRUPT_CONTAINER,
                () -> tampered(envelope, json -> json.put("iterations", 1000)));
        TestSupport.assertCode(BackupCryptoException.Code.CORRUPT_CONTAINER,
                () -> tampered(envelope, json -> json.put("saltBase64",
                        Base64.getEncoder().encodeToString(TestSupport.filled(65, 1)))));
        TestSupport.assertCode(BackupCryptoException.Code.CORRUPT_CONTAINER,
                () -> tampered(envelope, json -> json.put("nonceBase64",
                        Base64.getEncoder().encodeToString(TestSupport.filled(11, 1)))));
        TestSupport.assertCode(BackupCryptoException.Code.CORRUPT_CONTAINER,
                () -> tampered(envelope, json -> json.put("ciphertextBase64",
                        Base64.getEncoder().encodeToString(TestSupport.filled(5000, 1)))));
        TestSupport.assertCode(BackupCryptoException.Code.CORRUPT_CONTAINER,
                () -> tampered(envelope, json -> json.put("aadBase64",
                        Base64.getEncoder().encodeToString(TestSupport.filled(513, 1)))));
        TestSupport.assertCode(BackupCryptoException.Code.CORRUPT_CONTAINER,
                () -> tampered(envelope, json -> json.put("saltBase64", "***")));
        TestSupport.assertCode(BackupCryptoException.Code.CORRUPT_CONTAINER,
                () -> tampered(envelope, json -> json.put("unknown", "x")));
        Map<String, Object> missing = new LinkedHashMap<>(envelope.toJsonMap());
        missing.remove("label");
        TestSupport.assertCode(BackupCryptoException.Code.CORRUPT_CONTAINER,
                () -> KeyEnvelope.fromJson(missing));

        TestSupport.assertCode(BackupCryptoException.Code.INVALID_ARGUMENT,
                () -> new KeyEnvelope(envelope.envelopeId(), "workspace-A",
                        KeyEnvelope.TYPE_RECOVERY, 1, KeyEnvelope.KDF_PBKDF2_HMAC_SHA256,
                        1000, envelope.saltBase64(), KeyEnvelope.CIPHER_AES_256_GCM,
                        envelope.nonceBase64(), envelope.ciphertextBase64(),
                        envelope.aadBase64(), "", envelope.createdAt()));
    }

    @Test
    @DisplayName("轮换后：新信封解出新 bundle，旧信封仍解出旧 DEK，WMK 保持一致")
    void rotationKeepsOldEnvelopesUsable() {
        Path root = newRoot();
        TestSupport.FakeKeyProtector protector = new TestSupport.FakeKeyProtector();
        WorkspaceKeyStore store = new WorkspaceKeyStore(root, "workspace-A", protector);
        BackupKeyBundle version1 = store.initialize();
        RecoveryCredential credential = RecoveryCredential.generate();
        KeyEnvelope envelope1 = RecoveryEnvelopeCodec.wrap(credential, version1, "v1");

        BackupKeyBundle version2 = store.rotate();
        KeyEnvelope envelope2 = RecoveryEnvelopeCodec.wrap(credential, version2, "v2");

        BackupKeyBundle recovered1 = RecoveryEnvelopeCodec.unwrap(envelope1, credential,
                "workspace-A", 1);
        BackupKeyBundle recovered2 = RecoveryEnvelopeCodec.unwrap(envelope2, credential,
                "workspace-A", 2);
        assertArrayEquals(version1.copyWmk(), recovered1.copyWmk());
        assertArrayEquals(version2.copyWmk(), recovered2.copyWmk());
        assertArrayEquals(version1.copyDek(), recovered1.copyDek());
        assertArrayEquals(version2.copyDek(), recovered2.copyDek());
        assertFalse(java.util.Arrays.equals(recovered1.copyDek(), recovered2.copyDek()));
        assertArrayEquals(version1.copyWmk(), recovered2.copyWmk());
    }
}
