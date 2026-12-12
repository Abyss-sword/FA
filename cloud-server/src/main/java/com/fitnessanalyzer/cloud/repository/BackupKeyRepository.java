package com.fitnessanalyzer.cloud.repository;

import com.fitnessanalyzer.cloud.domain.BackupKeyEnvelope;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** {@code fa_workspace_key_envelope} 访问；服务端只保存客户端加密后的信封。 */
@Repository
public class BackupKeyRepository {

    private static final String COLUMNS = """
            id, workspace_id, created_by_account_id, envelope_type, key_version, kdf,
            kdf_iterations, kdf_salt, cipher, ciphertext, nonce, aad, label, created_at, revoked_at
            """;

    private final JdbcClient jdbc;

    public BackupKeyRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(BackupKeyEnvelope envelope) {
        jdbc.sql("""
                        INSERT INTO fa_workspace_key_envelope
                            (id, workspace_id, created_by_account_id, envelope_type, key_version, kdf,
                             kdf_iterations, kdf_salt, cipher, ciphertext, nonce, aad, label, created_at)
                        VALUES (:id, :workspaceId, :accountId, :envelopeType, :keyVersion, :kdf,
                                :kdfIterations, :kdfSalt, :cipher, :ciphertext, :nonce, :aad, :label, :createdAt)
                        """)
                .param("id", envelope.id())
                .param("workspaceId", envelope.workspaceId())
                .param("accountId", envelope.createdByAccountId())
                .param("envelopeType", envelope.envelopeType())
                .param("keyVersion", envelope.keyVersion())
                .param("kdf", envelope.kdf())
                .param("kdfIterations", envelope.kdfIterations())
                .param("kdfSalt", envelope.kdfSalt())
                .param("cipher", envelope.cipher())
                .param("ciphertext", envelope.ciphertext())
                .param("nonce", envelope.nonce())
                .param("aad", envelope.aad())
                .param("label", envelope.label())
                .param("createdAt", OffsetDateTime.ofInstant(envelope.createdAt(), java.time.ZoneOffset.UTC))
                .update();
    }

    public List<BackupKeyEnvelope> listByWorkspace(UUID workspaceId) {
        return jdbc.sql("SELECT " + COLUMNS + """
                        FROM fa_workspace_key_envelope
                        WHERE workspace_id = :workspaceId
                        ORDER BY key_version DESC, created_at DESC, id
                        """)
                .param("workspaceId", workspaceId)
                .query(this::map)
                .list();
    }

    public Optional<BackupKeyEnvelope> findByIdAndWorkspace(UUID envelopeId, UUID workspaceId) {
        return jdbc.sql("SELECT " + COLUMNS + """
                        FROM fa_workspace_key_envelope
                        WHERE id = :id AND workspace_id = :workspaceId
                        """)
                .param("id", envelopeId)
                .param("workspaceId", workspaceId)
                .query(this::map)
                .optional();
    }

    public int revoke(UUID envelopeId, UUID workspaceId) {
        return jdbc.sql("""
                        UPDATE fa_workspace_key_envelope
                        SET revoked_at = now()
                        WHERE id = :id AND workspace_id = :workspaceId AND revoked_at IS NULL
                        """)
                .param("id", envelopeId)
                .param("workspaceId", workspaceId)
                .update();
    }

    public long countActiveByKeyVersion(UUID workspaceId, int keyVersion, UUID excludedId) {
        Long count = jdbc.sql("""
                        SELECT count(*) FROM fa_workspace_key_envelope
                        WHERE workspace_id = :workspaceId AND key_version = :keyVersion
                          AND revoked_at IS NULL AND id <> :excludedId
                        """)
                .param("workspaceId", workspaceId)
                .param("keyVersion", keyVersion)
                .param("excludedId", excludedId)
                .query(Long.class)
                .single();
        return count == null ? 0L : count;
    }

    /** 工作区/账号注销联动：撤销全部仍活跃的恢复信封。 */
    public int revokeAllForWorkspace(UUID workspaceId) {
        return jdbc.sql("""
                        UPDATE fa_workspace_key_envelope
                        SET revoked_at = now()
                        WHERE workspace_id = :workspaceId AND revoked_at IS NULL
                        """)
                .param("workspaceId", workspaceId)
                .update();
    }

    private BackupKeyEnvelope map(ResultSet rs, int rowNum) throws SQLException {
        return new BackupKeyEnvelope(
                rs.getObject("id", UUID.class),
                rs.getObject("workspace_id", UUID.class),
                rs.getObject("created_by_account_id", UUID.class),
                rs.getString("envelope_type"),
                rs.getInt("key_version"),
                rs.getString("kdf"),
                rs.getInt("kdf_iterations"),
                rs.getString("kdf_salt"),
                rs.getString("cipher"),
                rs.getString("ciphertext"),
                rs.getString("nonce"),
                rs.getString("aad"),
                rs.getString("label"),
                AccountRepository.toInstant(rs.getObject("created_at", OffsetDateTime.class)),
                AccountRepository.toInstant(rs.getObject("revoked_at", OffsetDateTime.class)));
    }
}
