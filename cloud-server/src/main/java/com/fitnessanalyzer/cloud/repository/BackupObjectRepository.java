package com.fitnessanalyzer.cloud.repository;

import com.fitnessanalyzer.cloud.domain.BackupObject;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** {@code fa_backup_object} 访问；对象始终通过 backup_id + workspace 归属校验。 */
@Repository
public class BackupObjectRepository {

    private static final String COLUMNS =
            "id, backup_id, chunk_index, object_key, sha256, ciphertext_bytes, created_at\n";

    private final JdbcClient jdbc;

    public BackupObjectRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(BackupObject object) {
        jdbc.sql("""
                        INSERT INTO fa_backup_object
                            (id, backup_id, chunk_index, object_key, sha256, ciphertext_bytes, created_at)
                        VALUES (:id, :backupId, :chunkIndex, :objectKey, :sha256, :ciphertextBytes, :createdAt)
                        """)
                .param("id", object.id())
                .param("backupId", object.backupId())
                .param("chunkIndex", object.chunkIndex())
                .param("objectKey", object.objectKey())
                .param("sha256", object.sha256())
                .param("ciphertextBytes", object.ciphertextBytes())
                .param("createdAt", OffsetDateTime.ofInstant(object.createdAt(), java.time.ZoneOffset.UTC))
                .update();
    }

    public Optional<BackupObject> findByBackupIdAndChunkIndex(UUID backupId, int chunkIndex) {
        return jdbc.sql("SELECT " + COLUMNS + """
                        FROM fa_backup_object
                        WHERE backup_id = :backupId AND chunk_index = :chunkIndex
                        """)
                .param("backupId", backupId)
                .param("chunkIndex", chunkIndex)
                .query(this::map)
                .optional();
    }

    public List<BackupObject> listByBackupId(UUID backupId) {
        return jdbc.sql("SELECT " + COLUMNS + """
                        FROM fa_backup_object
                        WHERE backup_id = :backupId
                        ORDER BY chunk_index
                        """)
                .param("backupId", backupId)
                .query(this::map)
                .list();
    }

    public long sumBytes(UUID backupId) {
        Long sum = jdbc.sql("SELECT COALESCE(sum(ciphertext_bytes), 0) FROM fa_backup_object WHERE backup_id = :backupId")
                .param("backupId", backupId)
                .query(Long.class)
                .single();
        return sum == null ? 0L : sum;
    }

    /** 删除备份的全部对象行并返回释放的密文字节；workspace 归属由 manifest 双重限定。 */
    public long deleteByBackupReturningBytes(UUID workspaceId, UUID backupId) {
        List<Integer> sizes = jdbc.sql("""
                        DELETE FROM fa_backup_object o
                        USING fa_backup_manifest m
                        WHERE o.backup_id = m.id AND m.workspace_id = :workspaceId
                          AND o.backup_id = :backupId
                        RETURNING o.ciphertext_bytes
                        """)
                .param("workspaceId", workspaceId)
                .param("backupId", backupId)
                .query(Integer.class)
                .list();
        long total = 0;
        for (Integer size : sizes) {
            total += size == null ? 0 : size;
        }
        return total;
    }

    public long deleteByObjectKeyReturningBytes(UUID workspaceId, String objectKey) {
        List<Integer> sizes = jdbc.sql("""
                        DELETE FROM fa_backup_object o
                        USING fa_backup_manifest m
                        WHERE o.backup_id = m.id AND m.workspace_id = :workspaceId
                          AND o.object_key = :objectKey
                        RETURNING o.ciphertext_bytes
                        """)
                .param("workspaceId", workspaceId)
                .param("objectKey", objectKey)
                .query(Integer.class)
                .list();
        long total = 0;
        for (Integer size : sizes) {
            total += size == null ? 0 : size;
        }
        return total;
    }

    public boolean existsByObjectKey(String objectKey) {
        Integer count = jdbc.sql("SELECT count(*) FROM fa_backup_object WHERE object_key = :objectKey")
                .param("objectKey", objectKey)
                .query(Integer.class)
                .single();
        return count != null && count > 0;
    }

    private BackupObject map(ResultSet rs, int rowNum) throws SQLException {
        return new BackupObject(
                rs.getObject("id", UUID.class),
                rs.getObject("backup_id", UUID.class),
                rs.getInt("chunk_index"),
                rs.getString("object_key"),
                rs.getString("sha256"),
                rs.getInt("ciphertext_bytes"),
                AccountRepository.toInstant(rs.getObject("created_at", OffsetDateTime.class)));
    }
}