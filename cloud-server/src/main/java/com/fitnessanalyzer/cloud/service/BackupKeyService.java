package com.fitnessanalyzer.cloud.service;

import com.fitnessanalyzer.cloud.domain.Account;
import com.fitnessanalyzer.cloud.domain.BackupKeyEnvelope;
import com.fitnessanalyzer.cloud.repository.BackupKeyRepository;
import com.fitnessanalyzer.cloud.repository.BackupManifestRepository;
import com.fitnessanalyzer.cloud.web.ApiException;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.CreateKeyEnvelopeRequest;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.KeyEnvelopeResponse;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 工作区恢复密钥信封。信封由客户端用恢复口令派生密钥后加密；服务端只保存
 * base64 密文与 KDF 参数，无法解密，也不接受明文口令/数据密钥。
 */
@Service
public class BackupKeyService {

    private static final String ENVELOPE_TYPE = "RECOVERY";
    private static final String KDF = "PBKDF2-HMAC-SHA256";
    private static final String CIPHER = "AES-256-GCM";
    private static final int MIN_ITERATIONS = 100_000;
    private static final int MAX_ITERATIONS = 2_000_000;

    private final BackupAccessGuard accessGuard;
    private final BackupKeyRepository keys;
    private final BackupManifestRepository manifests;
    private final AuditService auditService;

    public BackupKeyService(BackupAccessGuard accessGuard, BackupKeyRepository keys,
            BackupManifestRepository manifests, AuditService auditService) {
        this.accessGuard = accessGuard;
        this.keys = keys;
        this.manifests = manifests;
        this.auditService = auditService;
    }

    public List<KeyEnvelopeResponse> list(Account account, UUID workspaceId) {
        accessGuard.requireOwner(account, workspaceId);
        return keys.listByWorkspace(workspaceId).stream().map(BackupKeyService::response).toList();
    }

    @Transactional
    public KeyEnvelopeResponse create(Account account, UUID workspaceId,
            CreateKeyEnvelopeRequest request) {
        accessGuard.requireOwner(account, workspaceId);
        if (request == null) {
            throw ApiException.validation("key envelope is required");
        }
        String envelopeType = requireEquals(request.envelopeType(), ENVELOPE_TYPE, "envelopeType");
        int keyVersion = requireKeyVersion(request.keyVersion());
        String kdf = requireEquals(request.kdf(), KDF, "kdf");
        int iterations = requireIterations(request.kdfIterations());
        String kdfSalt = requireBase64(request.kdfSalt(), "kdfSalt", 512, 1);
        String cipher = requireEquals(request.cipher(), CIPHER, "cipher");
        String ciphertext = requireBase64(request.ciphertext(), "ciphertext", 16_384, 1);
        String nonce = requireBase64(request.nonce(), "nonce", 64, 1);
        String aad = request.aad() == null ? null
                : requireBase64(request.aad(), "aad", 512, 1);
        String label = validateLabel(request.label());

        UUID envelopeId = parseEnvelopeId(request.envelopeId());
        BackupKeyEnvelope envelope = new BackupKeyEnvelope(envelopeId, workspaceId,
                account.id(), envelopeType, keyVersion, kdf, iterations, kdfSalt, cipher,
                ciphertext, nonce, aad, label, Instant.now(), null);
        try {
            keys.insert(envelope);
        } catch (org.springframework.dao.DuplicateKeyException duplicate) {
            throw ApiException.conflict("envelope_conflict",
                    "envelopeId is already used by another key envelope");
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("envelopeId", envelope.id().toString());
        detail.put("keyVersion", keyVersion);
        auditService.recordSuccess(account, "backup.key.create", "backup_key",
                envelope.id().toString(), workspaceId, detail);
        return response(envelope);
    }

    /**
     * 撤销信封。若该 keyVersion 仍有 COMMITTED 备份，且撤销后没有任何其它活跃
     * RECOVERY 信封覆盖该版本，则 409 {@code envelope_in_use}（force=true 可强制）。
     */
    @Transactional
    public void revoke(Account account, UUID workspaceId, UUID envelopeId, boolean force) {
        accessGuard.requireOwner(account, workspaceId);
        BackupKeyEnvelope envelope = keys.findByIdAndWorkspace(envelopeId, workspaceId)
                .orElseThrow(() -> ApiException.notFound("Backup key envelope not found"));
        if (envelope.revokedAt() != null) {
            return;
        }
        long committedForVersion = manifests.countCommittedForKeyVersion(workspaceId,
                envelope.keyVersion());
        long otherActive = keys.countActiveByKeyVersion(workspaceId, envelope.keyVersion(),
                envelope.id());
        if (committedForVersion > 0 && otherActive == 0 && !force) {
            throw new ApiException(HttpStatus.CONFLICT, "envelope_in_use",
                    "Committing backups still depend on this key version; force=true is required");
        }
        keys.revoke(envelope.id(), workspaceId);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("envelopeId", envelope.id().toString());
        detail.put("keyVersion", envelope.keyVersion());
        detail.put("forced", force);
        detail.put("backupsUsingVersion", committedForVersion);
        auditService.recordSuccess(account, "backup.key.revoke", "backup_key",
                envelope.id().toString(), workspaceId, detail);
    }

    private static KeyEnvelopeResponse response(BackupKeyEnvelope envelope) {
        return new KeyEnvelopeResponse(envelope.id(), envelope.envelopeType(), envelope.keyVersion(),
                envelope.kdf(), envelope.kdfIterations(), envelope.kdfSalt(), envelope.cipher(),
                envelope.ciphertext(), envelope.nonce(), envelope.aad(), envelope.label(),
                envelope.createdAt(), envelope.revokedAt());
    }

    private static String requireEquals(String value, String expected, String field) {
        if (value == null || !expected.equals(value.trim())) {
            throw ApiException.validation(field + " must be " + expected);
        }
        return expected;
    }

    /** 客户端可提供稳定 envelopeId（它参与客户端 AAD，必须在服务端保持不变）。 */
    private static UUID parseEnvelopeId(String value) {
        if (value == null || value.isBlank()) {
            return UUID.randomUUID();
        }
        try {
            return UUID.fromString(value.trim());
        } catch (IllegalArgumentException invalid) {
            throw ApiException.validation("envelopeId must be a UUID");
        }
    }

    private static int requireKeyVersion(Integer value) {
        if (value == null || value <= 0) {
            throw ApiException.validation("keyVersion must be positive");
        }
        return value;
    }

    private static int requireIterations(Integer value) {
        if (value == null || value < MIN_ITERATIONS || value > MAX_ITERATIONS) {
            throw ApiException.validation("kdfIterations must be between " + MIN_ITERATIONS
                    + " and " + MAX_ITERATIONS);
        }
        return value;
    }

    private static String requireBase64(String value, String field, long maxChars, int minDecoded) {
        if (value == null) {
            throw ApiException.validation(field + " is required");
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty() || trimmed.length() > maxChars) {
            throw ApiException.validation(field + " must be base64 with at most " + maxChars
                    + " characters");
        }
        try {
            byte[] decoded = Base64.getDecoder().decode(trimmed);
            if (decoded.length < minDecoded) {
                throw ApiException.validation(field + " must decode to at least " + minDecoded
                        + " byte(s)");
            }
        } catch (IllegalArgumentException invalid) {
            throw ApiException.validation(field + " must be valid standard base64");
        }
        return trimmed;
    }

    private static String validateLabel(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > 120) {
            throw ApiException.validation("label must be at most 120 characters");
        }
        return trimmed;
    }
}
