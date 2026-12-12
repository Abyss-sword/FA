package com.fitnessanalyzer.cloud.backup;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fitnessanalyzer.cloud.web.ApiException;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.ManifestInput;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * 备份清单校验器。所有字段在写库前重新校验；失败统一返回 400 {@code validation_error}，
 * 不信任客户端提供的任何“已校验”标记。
 */
@Component
public class BackupManifestValidator {

    public static final Set<String> SCOPE_KEYS = Set.of(
            "training", "diet", "body", "goals", "decisions", "photos", "aiChat", "agentMemory");

    private static final Pattern SHA256 = Pattern.compile("^[0-9a-fA-F]{64}$");

    private final ObjectMapper objectMapper;
    private final BackupProperties properties;

    public BackupManifestValidator(ObjectMapper objectMapper, BackupProperties properties) {
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    public ValidatedManifest validate(ManifestInput input) {
        if (input == null) {
            throw ApiException.validation("manifest is required");
        }
        String containerFormat = requireEquals(input.containerFormat(), "FABK-1", "containerFormat");
        String cipherSuite = requireEquals(input.cipherSuite(), "AES-256-GCM-CHUNKED-1", "cipherSuite");
        int schemaVersion = requireRange(input.schemaVersion(), 1, 10000, "schemaVersion");
        int keyVersion = requirePositive(input.keyVersion(), "keyVersion");
        int chunkSize = requireRange(input.chunkSize(), BackupProperties.MIN_CHUNK_SIZE,
                BackupProperties.MAX_CHUNK_SIZE, "chunkSize");
        int chunkCount = requireRange(input.chunkCount(), 1, BackupProperties.MAX_CHUNKS, "chunkCount");
        long plaintextBytes = requireNonNegative(input.plaintextBytes(), "plaintextBytes");
        if (plaintextBytes > BackupProperties.MAX_PLAINTEXT_BYTES) {
            throw ApiException.validation("plaintextBytes must be at most 80 GiB");
        }
        // 3.5-A 传输分块语义：ciphertextBytes 是整个 FABK-1 容器字节数（含认证头与
        // 各加密块），chunkCount = ceil(containerBytes / chunkSize)；不再有 +16*tag 等式。
        long ciphertextBytes = requirePositiveLong(input.ciphertextBytes(), "ciphertextBytes");
        long expectedChunkCount = (ciphertextBytes + chunkSize - 1L) / chunkSize;
        if (expectedChunkCount != chunkCount) {
            throw ApiException.validation(
                    "chunkCount must equal ceil(ciphertextBytes / chunkSize)");
        }
        String contentSha256 = normalizeSha256(input.contentSha256(), "contentSha256");
        Map<String, Boolean> scope = validateScope(input.scope());
        String deviceLabel = validateDeviceLabel(input.deviceLabel());
        Instant createdAt = input.createdAt() == null ? Instant.now() : input.createdAt();

        Map<String, Object> publicManifest = new LinkedHashMap<>();
        publicManifest.put("format", "fitnessanalyzer-backup-public-manifest-v1");
        publicManifest.put("containerFormat", containerFormat);
        publicManifest.put("cipherSuite", cipherSuite);
        publicManifest.put("schemaVersion", schemaVersion);
        publicManifest.put("keyVersion", keyVersion);
        publicManifest.put("chunkSize", chunkSize);
        publicManifest.put("chunkCount", chunkCount);
        publicManifest.put("plaintextBytes", plaintextBytes);
        publicManifest.put("ciphertextBytes", ciphertextBytes);
        publicManifest.put("contentSha256", contentSha256);
        publicManifest.put("scope", scope);
        publicManifest.put("createdAt", createdAt.toString());
        publicManifest.put("deviceLabel", deviceLabel);
        JsonNode node = objectMapper.valueToTree(publicManifest);
        try {
            byte[] serialized = objectMapper.writeValueAsString(node).getBytes(StandardCharsets.UTF_8);
            if (serialized.length > properties.getMaxManifestBytes()) {
                throw ApiException.validation(
                        "manifest serialization must not exceed " + properties.getMaxManifestBytes() + " bytes");
            }
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            // 固定字段不会序列化失败；保持 500，不向客户端泄露内部细节。
            throw new IllegalStateException("unable to serialize public manifest", ex);
        }
        return new ValidatedManifest(containerFormat, cipherSuite, schemaVersion, keyVersion,
                chunkSize, chunkCount, plaintextBytes, ciphertextBytes, contentSha256, scope,
                createdAt, deviceLabel, node);
    }

    /** 统一 64 位十六进制 SHA-256 的规范形式（小写）；格式错误返回 400。 */
    public static String normalizeSha256(String value, String fieldName) {
        String trimmed = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        if (!SHA256.matcher(trimmed).matches()) {
            throw ApiException.validation(fieldName + " must be a 64-character lowercase hex SHA-256");
        }
        return trimmed;
    }

    private static Map<String, Boolean> validateScope(Map<String, Object> scope) {
        if (scope == null || scope.isEmpty()) {
            throw ApiException.validation(
                    "manifest.scope must contain at least one of " + String.join(",", sortedScopeKeys()));
        }
        TreeMap<String, Boolean> normalized = new TreeMap<>();
        boolean anyTrue = false;
        for (Map.Entry<String, Object> entry : scope.entrySet()) {
            String key = entry.getKey();
            if (!SCOPE_KEYS.contains(key)) {
                throw ApiException.validation("manifest.scope contains an unsupported key: " + key);
            }
            if (!(entry.getValue() instanceof Boolean value)) {
                throw ApiException.validation("manifest.scope." + key + " must be a boolean");
            }
            normalized.put(key, value);
            anyTrue |= value;
        }
        if (!anyTrue) {
            throw ApiException.validation("manifest.scope must enable at least one data category");
        }
        return normalized;
    }

    private static String sortedScopeKeys() {
        return String.join(",", SCOPE_KEYS.stream().sorted().toList());
    }

    private static String validateDeviceLabel(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > 120) {
            throw ApiException.validation("manifest.deviceLabel must be at most 120 characters");
        }
        return trimmed;
    }

    private static String requireEquals(String value, String expected, String field) {
        if (value == null || !expected.equals(value.trim())) {
            throw ApiException.validation(field + " must be " + expected);
        }
        return expected;
    }

    private static int requireRange(Integer value, int min, int max, String field) {
        if (value == null) {
            throw ApiException.validation(field + " is required");
        }
        if (value < min || value > max) {
            throw ApiException.validation(field + " must be between " + min + " and " + max);
        }
        return value;
    }

    private static int requirePositive(Integer value, String field) {
        if (value == null) {
            throw ApiException.validation(field + " is required");
        }
        if (value <= 0) {
            throw ApiException.validation(field + " must be positive");
        }
        return value;
    }

    private static long requireNonNegative(Long value, String field) {
        if (value == null) {
            throw ApiException.validation(field + " is required");
        }
        if (value < 0) {
            throw ApiException.validation(field + " must be zero or positive");
        }
        return value;
    }

    private static long requirePositiveLong(Long value, String field) {
        if (value == null) {
            throw ApiException.validation(field + " is required");
        }
        if (value <= 0) {
            throw ApiException.validation(field + " must be positive");
        }
        return value;
    }

    /** 通过校验的清单；publicManifest 是服务端重建的公开清单，不含客户端任意内容。 */
    public record ValidatedManifest(
            String containerFormat,
            String cipherSuite,
            int schemaVersion,
            int keyVersion,
            int chunkSize,
            int chunkCount,
            long plaintextBytes,
            long ciphertextBytes,
            String contentSha256,
            Map<String, Boolean> scope,
            Instant createdAt,
            String deviceLabel,
            JsonNode publicManifest) {
    }
}