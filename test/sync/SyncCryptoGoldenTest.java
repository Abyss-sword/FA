package sync;

import application.sync.SyncEnvelopeCodec;
import application.sync.SyncException;
import application.sync.SyncKeyDerivation;
import application.sync.SyncSessionRecord;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import util.SimpleJson;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 契约 §2.1/§2.2 跨语言金标：HKDF、PBKDF2、记录加密与完整 SESSION 记录必须逐字节命中。
 *
 * <p>这些常量来自冻结契约，任何一侧算法/参数/字段顺序变化都会让测试失败。禁止为了让测试
 * 通过而修改期望值——先证明实现符合契约。</p>
 */
class SyncCryptoGoldenTest {

    static final String WORKSPACE = "11111111-2222-3333-4444-555555555555";
    static final String SYNC_KEY_HEX =
            "ee8383e70b6594abbc958d26185852a5ff477e2840df5ed4e406fd7a9750fea2";
    static final String SESSION_ENTITY = "33333333-4444-5555-6666-777777777777";
    static final String SESSION_CIPHERTEXT =
            "F5nmOE32baV9QZAr5SfhC1NsUPfO/OAIUEM+gbiuB6j/PDtwcTvnrLuYPjZ8GIb1GwxHCal6Vb6g4qf3n+WG0P+aKMsv4m7rpJ6k8FHXAw/saB78c555FTF3YVz5I75U0OgSQ9CPsNPcaJFCpgtl8CTMcfOTnYFe1AjoLNOLfZTs0DoXBTI6IqlIeNuA3zKQJVkDDzz0MqDe8exqOAa9FHg+pkhtSbvJARRv7SzpfD4EdKSASqEwZ3NvL+PfQd9sTrrEj4hvyMog8dt2dUZSIlJg/IVV6jrVCeW2RH0gE7LD/8tID3Q6kkGLi6jRTqH2fpC7X2ToHBAoMBvGpzMCL+WQPzJXAyzpvoy42cw+csOkqyB0k0J+9wcHikFoq+Ps79+qkMnkfCBrEpCT/zTrlxdBkjHJ3EIsFw7ysHnCpo1JDK1n0Tl+68n11thZ1OW6GsmWN8gdd8u+MhhK14EAIXyGFLEWUtidKzxwsjM8sksXsbU2+YcYrxy3HAmPG9HrudyfGeZKdQyCJIEW+zWub07YTHvM0Rsc2O56IGxcTbKkiNbvg+wevgQx3JxujJXiNAk+ayRQve+Rh6fam7Kn6HWShYFllE9fmRLtjgqt7trbzThdgFpgjz8LN/X5VN3C83I5vAFlkmcUAgfPpwIXL3JxG33BTGd/xFnnWiCJrNOhMg2mGZsGeqmnUpjvtfdMQVCxDsuppQAZjqx0jo93cu2UD9h6p0Xuzrk+1ZePrnSOxpfIUuuBURMeuoCR8P+XQcm48JNfYep4V9Fdh1PEYCqCGGQ21J+asZ49SxYdw0tHQ5jGJ8eZWs3I6Z/saYwydPnKN3B6RmD92rLkuWB9gSsPaSjbivzXCL8sfX2WfBSke1OJ6w4NhinA4d28c4XIpFfjomMnRIVRQPsh/TikBEVVf/4B2gw6nwyF/MVBVoEOAg0GuCaSNyl7II1cRbtNby4hRLUbaLFRbsMX/eG1DqCtaWFEI1pCRDvpx5P+VVaqcSdtV6l9xEtiAJEkjDX917fz7rdcvQ9Xl+zufKsCCXXBPXn9enaA59/9ow8n2zApD7m8NqczB/65HmuuL1aL/Fyj";
    static final String SESSION_PLAINTEXT_SHA256 =
            "1ff31a823fd4b0a4034cbba263ca2966e19ba0fa91f991055e6fefb53b6b0681";
    static final String SESSION_PLAINTEXT = "{\"format\":\"FA-SYNC-SESSION/1\",\"sessionUuid\":\"33333333-4444-5555-6666-777777777777\",\"clientId\":\"33333333-4444-5555-6666-777777777777\",\"sessionDate\":\"2026-12-07\",\"planName\":\"Push A\",\"workoutUuid\":\"22222222-3333-4444-5555-666666666666\",\"sourcePlannedDate\":\"2026-12-07\",\"prescriptionRevision\":3,\"title\":\"Push A\",\"startedAt\":\"2026-12-07T08:00:00Z\",\"endedAt\":\"2026-12-07T08:40:00Z\",\"zoneId\":\"Asia/Shanghai\",\"deviceId\":\"44444444-5555-6666-7777-888888888888\",\"createdAt\":\"2026-12-07T08:40:05Z\",\"exercises\":[{\"exerciseId\":1,\"name\":\"Bench Press\",\"sets\":[{\"setUuid\":\"55555555-6666-7777-8888-999999999999\",\"clientId\":\"55555555-6666-7777-8888-999999999999\",\"revision\":1,\"weightKg\":60.0,\"reps\":8,\"completed\":true,\"completedAt\":\"2026-12-07T08:10:00Z\",\"rpe\":8,\"rir\":2,\"warmup\":false,\"failed\":false,\"restSeconds\":90}]}]}";

    static byte[] wmk() {
        byte[] key = new byte[32];
        for (int index = 0; index < key.length; index++) {
            key[index] = (byte) index;
        }
        return key;
    }

    static SyncSessionRecord goldenSession() {
        return new SyncSessionRecord(SESSION_ENTITY, SESSION_ENTITY, LocalDate.parse("2026-12-07"),
                "Push A", "22222222-3333-4444-5555-666666666666", LocalDate.parse("2026-12-07"),
                3, "Push A", "2026-12-07T08:00:00Z", "2026-12-07T08:40:00Z", "Asia/Shanghai",
                "44444444-5555-6666-7777-888888888888", "2026-12-07T08:40:05Z",
                List.of(new SyncSessionRecord.Exercise(1, "Bench Press",
                        List.of(new SyncSessionRecord.Set("55555555-6666-7777-8888-999999999999",
                                "55555555-6666-7777-8888-999999999999", 1, 60.0, 8, true,
                                "2026-12-07T08:10:00Z", 8.0, 2.0, false, false, 90)))));
    }

    @Test
    void hkdfMatchesContractGolden() {
        byte[] syncKey = SyncKeyDerivation.derive(wmk(), WORKSPACE, 1);
        assertEquals(SYNC_KEY_HEX, hex(syncKey));
        // 用途绑定：workspace 或 keyVersion 变化必须得到不同密钥。
        assertFalse(SYNC_KEY_HEX.equals(hex(SyncKeyDerivation.derive(wmk(),
                "11111111-2222-3333-4444-555555555550", 1))));
        assertFalse(SYNC_KEY_HEX.equals(hex(SyncKeyDerivation.derive(wmk(), WORKSPACE, 2))));
    }

    @Test
    void pbkdf2MatchesContractGolden() {
        byte[] secret = new byte[16];
        byte[] salt = new byte[16];
        for (int index = 0; index < 16; index++) {
            secret[index] = (byte) index;
            salt[index] = (byte) (0x10 + index);
        }
        byte[] kek = SyncEnvelopeCodec.deriveKek(secret, salt, SyncEnvelopeCodec.PBKDF2_ITERATIONS);
        assertEquals("360ffa278005a827f5e35336c5e06cafa997f3bc9b00122d47b5c0dc3979d608",
                hex(kek));
    }

    @Test
    void recordEncryptionMatchesContractGolden() {
        byte[] syncKey = SyncKeyDerivation.derive(wmk(), WORKSPACE, 1);
        byte[] nonce = hexToBytes("000102030405060708090a0b");
        String payload = SyncEnvelopeCodec.sealRecordWithNonce(syncKey, WORKSPACE, "SESSION",
                "22222222-3333-4444-5555-666666666666", 1, 1,
                "{\"hello\":\"sync\"}".getBytes(StandardCharsets.UTF_8), nonce);
        assertEquals("tFlMT11bYc772+zPHcSKvYIRkhSI/fts5nPV+wtkZeE=", ciphertextOf(payload));
        // 解回明文，验证 AAD 四元组绑定。
        byte[] opened = SyncEnvelopeCodec.openRecord(payload, syncKey, WORKSPACE, "SESSION",
                "22222222-3333-4444-5555-666666666666", 1);
        assertEquals("{\"hello\":\"sync\"}", new String(opened, StandardCharsets.UTF_8));
        assertThrows(SyncException.class, () -> SyncEnvelopeCodec.openRecord(payload, syncKey,
                WORKSPACE, "SESSION", "22222222-3333-4444-5555-666666666667", 1));
    }

    @Test
    void fullSessionRecordMatchesContractGolden() {
        String plaintext = goldenSession().toPlaintextJson();
        assertEquals(SESSION_PLAINTEXT, plaintext);
        assertEquals(SESSION_PLAINTEXT_SHA256, sha256Hex(plaintext));
        byte[] syncKey = SyncKeyDerivation.derive(wmk(), WORKSPACE, 1);
        String payload = SyncEnvelopeCodec.sealRecordWithNonce(syncKey, WORKSPACE, "SESSION",
                SESSION_ENTITY, 1, 1, plaintext.getBytes(StandardCharsets.UTF_8),
                hexToBytes("101112131415161718191a1b"));
        assertEquals(SESSION_CIPHERTEXT, ciphertextOf(payload));
        // payload 是 base64(UTF8(JSON({v,alg,keyVersion,nonce,ciphertext})))。
        String envelopeJson = new String(Base64.getDecoder().decode(payload),
                StandardCharsets.UTF_8);
        Map<String, Object> envelope = asObject(SimpleJson.parse(envelopeJson));
        assertEquals(1, ((Number) envelope.get("v")).intValue());
        assertEquals("AES-256-GCM", envelope.get("alg"));
        assertEquals(1, ((Number) envelope.get("keyVersion")).intValue());
        // nonce 在信封 JSON 里按契约 §3.1 使用 Base64（12B → 16 字符）。
        assertEquals(Base64.getEncoder().encodeToString(hexToBytes("101112131415161718191a1b")),
                envelope.get("nonce"));
        assertEquals(SESSION_CIPHERTEXT, envelope.get("ciphertext"));
        // 桌面侧用同一记录解密并还原字段（跨端导入闭环）。
        byte[] opened = SyncEnvelopeCodec.openRecord(payload, syncKey, WORKSPACE, "SESSION",
                SESSION_ENTITY, 1);
        SyncSessionRecord parsed = SyncSessionRecord.fromPlaintextJson(
                new String(opened, StandardCharsets.UTF_8));
        assertEquals(goldenSession(), parsed);
    }

    @Test
    void deterministicSealIsStableAndPlaintextBound() {
        byte[] syncKey = SyncKeyDerivation.derive(wmk(), WORKSPACE, 1);
        byte[] plaintext = "{\"format\":\"FA-SYNC-SCHEDULE/1\",\"n\":1}"
                .getBytes(StandardCharsets.UTF_8);
        String first = SyncEnvelopeCodec.sealRecordDeterministic(syncKey, WORKSPACE, "SCHEDULE",
                "22222222-3333-4444-5555-666666666666", 2, 1, plaintext);
        String second = SyncEnvelopeCodec.sealRecordDeterministic(syncKey, WORKSPACE, "SCHEDULE",
                "22222222-3333-4444-5555-666666666666", 2, 1, plaintext);
        assertEquals(first, second, "同内容重复发布必须得到逐字节相同的 payload（契约 §3.2）");
        byte[] changed = "{\"format\":\"FA-SYNC-SCHEDULE/1\",\"n\":2}"
                .getBytes(StandardCharsets.UTF_8);
        String third = SyncEnvelopeCodec.sealRecordDeterministic(syncKey, WORKSPACE, "SCHEDULE",
                "22222222-3333-4444-5555-666666666666", 2, 1, changed);
        assertNotEquals(first, third, "内容变化必须改变 nonce/密文，不得复用 GCM nonce");
        assertArrayEquals(plaintext, SyncEnvelopeCodec.openRecord(first, syncKey, WORKSPACE,
                "SCHEDULE", "22222222-3333-4444-5555-666666666666", 2));
        assertThrows(SyncException.class, () -> SyncEnvelopeCodec.openRecord(first, syncKey,
                WORKSPACE, "SCHEDULE", "22222222-3333-4444-5555-666666666666", 3));
    }

    @Test
    void keyEnvelopeRoundTripsAndRejectsWrongCredential() {
        byte[] syncKey = SyncKeyDerivation.derive(wmk(), WORKSPACE, 1);
        byte[] credential = new byte[16];
        for (int index = 0; index < 16; index++) {
            credential[index] = (byte) (0xA0 + index);
        }
        byte[] salt = new byte[16];
        byte[] nonce = new byte[12];
        for (int index = 0; index < 12; index++) {
            nonce[index] = (byte) (0x30 + index);
        }
        String envelopeId = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee";
        String envelope = SyncEnvelopeCodec.createKeyEnvelope(credential, WORKSPACE, 1, syncKey,
                salt, nonce, envelopeId);
        Map<String, Object> json = asObject(SimpleJson.parse(envelope));
        assertEquals("AES-256-GCM", json.get("alg"));
        assertEquals("PBKDF2-HMAC-SHA256", json.get("kdf"));
        assertEquals(210000, ((Number) json.get("iterations")).intValue());
        assertEquals(WORKSPACE, json.get("workspaceId"));
        assertEquals(1, ((Number) json.get("keyVersion")).intValue());
        assertEquals(Base64.getEncoder().encodeToString(salt), json.get("salt"));
        assertEquals(Base64.getEncoder().encodeToString(nonce), json.get("nonce"));
        assertEquals(Base64.getEncoder().encodeToString(("FA-SYNC-ENVELOPE/1|" + WORKSPACE
                + "|1|" + envelopeId + "|" + Base64.getEncoder().encodeToString(salt))
                .getBytes(StandardCharsets.UTF_8)), json.get("aad"));
        byte[] opened = SyncEnvelopeCodec.openKeyEnvelope(envelope, credential, WORKSPACE, 1);
        assertArrayEquals(syncKey, opened);
        byte[] wrong = credential.clone();
        wrong[0] ^= 0x01;
        SyncException failure = assertThrows(SyncException.class,
                () -> SyncEnvelopeCodec.openKeyEnvelope(envelope, wrong, WORKSPACE, 1));
        assertEquals(SyncException.Code.CRYPTO_FAILURE, failure.code());
        assertFalse(envelope.contains("syncKey"));
    }

    static String ciphertextOf(String payload) {
        String json = new String(Base64.getDecoder().decode(payload), StandardCharsets.UTF_8);
        Map<String, Object> map = asObject(SimpleJson.parse(json));
        assertNotNull(map.get("ciphertext"));
        assertTrue(map.containsKey("nonce"));
        return (String) map.get("ciphertext");
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> asObject(Object value) {
        return (Map<String, Object>) value;
    }

    static String hex(byte[] bytes) {
        return HexFormat.of().formatHex(bytes);
    }

    static byte[] hexToBytes(String text) {
        return HexFormat.of().parseHex(text);
    }

    static String sha256Hex(String text) {
        try {
            return hex(MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
