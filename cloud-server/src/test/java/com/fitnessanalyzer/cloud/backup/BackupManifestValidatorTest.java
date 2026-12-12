package com.fitnessanalyzer.cloud.backup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fitnessanalyzer.cloud.web.ApiException;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.ManifestInput;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 清单校验：范围、FABK-1 传输分块语义（chunkCount=ceil(containerBytes/chunkSize)）、
 * scope 白名单和 SHA-256 规范化。服务端不解析容器内部结构，不校验明文/密文长度差。
 */
class BackupManifestValidatorTest {

    private BackupProperties properties;
    private BackupManifestValidator validator;

    @BeforeEach
    void setUp() {
        properties = new BackupProperties();
        validator = new BackupManifestValidator(new ObjectMapper(), properties);
    }

    @Test
    void acceptsValidManifestAndNormalizesHashAndScope() {
        ManifestInput input = manifest("A".repeat(64), 1, 1000L, scope("training", true, "diet", false));

        BackupManifestValidator.ValidatedManifest validated = validator.validate(input);

        assertThat(validated.contentSha256()).isEqualTo("a".repeat(64));
        assertThat(validated.scope()).containsEntry("training", true).containsEntry("diet", false);
        assertThat(validated.publicManifest().get("format").asText())
                .isEqualTo("fitnessanalyzer-backup-public-manifest-v1");
        assertThat(validated.publicManifest().get("contentSha256").asText())
                .isEqualTo("a".repeat(64));
        assertThat(validated.ciphertextBytes()).isEqualTo(1000L);
    }

    @Test
    void acceptsPartialLastTransportChunk() {
        // 第一块 65536 + 最后一块 1000 → 2 个传输分块。
        ManifestInput input = manifest("a".repeat(64), 2, 66_536L, scope("training", true));
        assertThat(validator.validate(input).chunkCount()).isEqualTo(2);
    }

    @Test
    void rejectsChunkCountThatDoesNotMatchContainerSize() {
        // 1000 字节容器最多只需要 1 个传输分块。
        assertValidation(manifest("a".repeat(64), 2, 1000L, scope("training", true)));
        // 65536*2 字节容器需要 2 个分块，声明 3 个是冲突。
        assertValidation(manifest("a".repeat(64), 3, 131_072L, scope("training", true)));
    }

    @Test
    void rejectsUnknownScopeKey() {
        assertValidation(manifest("a".repeat(64), 1, 1000L, scope("unknown", true)));
    }

    @Test
    void rejectsNonBooleanScopeValue() {
        MutableOverrides overrides = new MutableOverrides();
        Map<String, Object> scope = new LinkedHashMap<>();
        scope.put("training", "true");
        overrides.values.put("scope", scope);
        assertValidation(manifest("a".repeat(64), 1, 1000L, overrides));
    }

    @Test
    void rejectsAllFalseScope() {
        assertValidation(manifest("a".repeat(64), 1, 1000L, scope("training", false)));
    }

    @Test
    void rejectsEmptyScope() {
        MutableOverrides empty = new MutableOverrides();
        empty.values.put("scope", new LinkedHashMap<String, Object>());
        assertValidation(manifest("a".repeat(64), 1, 1000L, empty));
    }

    @Test
    void enforcesChunkAndByteRanges() {
        assertValidation(manifest("a".repeat(64), 1, 1000L, scope("training", true)
                .with("chunkSize", 65_535)));
        assertValidation(manifest("a".repeat(64), 1, 1000L, scope("training", true)
                .with("chunkSize", 4_194_305)));
        assertValidation(manifest("a".repeat(64), 0, 1000L, scope("training", true)));
        assertValidation(manifest("a".repeat(64), 4097, 1000L, scope("training", true)));
        assertValidation(manifest("a".repeat(64), 1, 1000L, scope("training", true)
                .with("plaintextBytes", -1L)));
        assertValidation(manifest("a".repeat(64), 1, 1000L, scope("training", true)
                .with("plaintextBytes", BackupProperties.MAX_PLAINTEXT_BYTES + 1)));
        assertValidation(manifest("a".repeat(64), 1, 0L, scope("training", true)));
        assertValidation(manifest("a".repeat(64), 1, -1L, scope("training", true)));
    }

    @Test
    void rejectsWrongFormatsKeyVersionAndHash() {
        assertValidation(manifest("a".repeat(64), 1, 1000L, scope("training", true)
                .with("containerFormat", "FABK-2")));
        assertValidation(manifest("a".repeat(64), 1, 1000L, scope("training", true)
                .with("cipherSuite", "AES-256-CBC")));
        assertValidation(manifest("a".repeat(64), 1, 1000L, scope("training", true)
                .with("keyVersion", 0)));
        assertValidation(manifest("zz", 1, 1000L, scope("training", true)));
    }

    @Test
    void rejectsManifestLargerThanConfiguredLimit() {
        properties.setMaxManifestBytes(16);
        assertValidation(manifest("a".repeat(64), 1, 1000L, scope("training", true)));
    }

    @Test
    void normalizesUppercaseShaAndRejectsMalformedHashes() {
        assertThat(BackupManifestValidator.normalizeSha256("A".repeat(64), "hash"))
                .isEqualTo("a".repeat(64));
        assertThatThrownBy(() -> BackupManifestValidator.normalizeSha256("abc", "hash"))
                .isInstanceOfSatisfying(ApiException.class,
                        ex -> assertThat(ex.code()).isEqualTo("validation_error"));
    }

    private void assertValidation(ManifestInput input) {
        assertThatThrownBy(() -> validator.validate(input))
                .isInstanceOfSatisfying(ApiException.class, ex -> {
                    assertThat(ex.status().value()).isEqualTo(400);
                    assertThat(ex.code()).isEqualTo("validation_error");
                });
    }

    private static ManifestInput manifest(String sha, int chunkCount, long ciphertextBytes,
            MutableOverrides overrides) {
        return new ManifestInput(
                (String) overrides.values.getOrDefault("containerFormat", "FABK-1"),
                (String) overrides.values.getOrDefault("cipherSuite",
                        "AES-256-GCM-CHUNKED-1"),
                1,
                (Integer) overrides.values.getOrDefault("keyVersion", 1),
                (Integer) overrides.values.getOrDefault("chunkSize", 65_536),
                chunkCount,
                (Long) overrides.values.getOrDefault("plaintextBytes", 900L),
                ciphertextBytes,
                sha,
                (Map<String, Object>) overrides.values.getOrDefault("scope", scope("training", true)),
                Instant.parse("2026-12-07T00:00:00Z"),
                "Desktop");
    }

    private static MutableOverrides scope(String key, Object value) {
        MutableOverrides overrides = new MutableOverrides();
        Map<String, Object> scope = new LinkedHashMap<>();
        scope.put(key, value);
        overrides.values.put("scope", scope);
        return overrides;
    }

    private static MutableOverrides scope(String key1, Object value1, String key2, Object value2) {
        MutableOverrides overrides = scope(key1, value1);
        @SuppressWarnings("unchecked")
        Map<String, Object> scope = (Map<String, Object>) overrides.values.get("scope");
        scope.put(key2, value2);
        return overrides;
    }

    /** 简单可链式覆盖的测试构造器，避免为每个非法组合写一个 record。 */
    private static final class MutableOverrides {
        private final Map<String, Object> values = new LinkedHashMap<>();

        private MutableOverrides with(String key, Object value) {
            values.put(key, value);
            return this;
        }
    }
}