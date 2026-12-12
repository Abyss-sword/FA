package com.fitnessanalyzer.cloud.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * 客户端加密的工作区恢复密钥信封。服务端只保存 base64 密文和 KDF 参数，
 * 不接触恢复口令或数据密钥；{@code revokedAt} 非空表示不再作为恢复凭据。
 */
public record BackupKeyEnvelope(
        UUID id,
        UUID workspaceId,
        UUID createdByAccountId,
        String envelopeType,
        int keyVersion,
        String kdf,
        int kdfIterations,
        String kdfSalt,
        String cipher,
        String ciphertext,
        String nonce,
        String aad,
        String label,
        Instant createdAt,
        Instant revokedAt) {
}
