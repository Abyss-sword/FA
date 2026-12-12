package com.fitnessanalyzer.cloud.repository;

import com.fitnessanalyzer.cloud.domain.SyncReceipt;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** {@code fa_sync_receipt} 访问：同 receiptId + 同请求哈希幂等回放。 */
@Repository
public class SyncReceiptRepository {

    private final JdbcClient jdbc;

    public SyncReceiptRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<SyncReceipt> find(UUID workspaceId, UUID deviceId, UUID receiptId) {
        return jdbc.sql("""
                        SELECT workspace_id, device_id, receipt_id, request_sha256, response_json,
                               created_at
                        FROM fa_sync_receipt
                        WHERE workspace_id = :workspaceId
                          AND device_id = :deviceId
                          AND receipt_id = :receiptId
                        """)
                .param("workspaceId", workspaceId)
                .param("deviceId", deviceId)
                .param("receiptId", receiptId)
                .query(this::map)
                .optional();
    }

    /** @return true when inserted; false when this receipt already exists. */
    public boolean insert(SyncReceipt receipt) {
        return jdbc.sql("""
                        INSERT INTO fa_sync_receipt
                            (workspace_id, device_id, receipt_id, request_sha256, response_json)
                        VALUES (:workspaceId, :deviceId, :receiptId, :requestSha256, :responseJson)
                        ON CONFLICT (workspace_id, device_id, receipt_id) DO NOTHING
                        """)
                .param("workspaceId", receipt.workspaceId())
                .param("deviceId", receipt.deviceId())
                .param("receiptId", receipt.receiptId())
                .param("requestSha256", receipt.requestSha256())
                .param("responseJson", receipt.responseJson())
                .update() > 0;
    }

    private SyncReceipt map(ResultSet rs, int rowNum) throws SQLException {
        return new SyncReceipt(
                rs.getObject("workspace_id", UUID.class),
                rs.getObject("device_id", UUID.class),
                rs.getObject("receipt_id", UUID.class),
                rs.getString("request_sha256"),
                rs.getString("response_json"),
                AccountRepository.toInstant(rs.getObject("created_at", OffsetDateTime.class)));
    }
}
