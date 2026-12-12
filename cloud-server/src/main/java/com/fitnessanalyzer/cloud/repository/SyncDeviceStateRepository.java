package com.fitnessanalyzer.cloud.repository;

import com.fitnessanalyzer.cloud.domain.SyncDeviceState;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** {@code fa_sync_device_state} 访问：ack 游标单调不减。 */
@Repository
public class SyncDeviceStateRepository {

    private final JdbcClient jdbc;

    public SyncDeviceStateRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<SyncDeviceState> find(UUID workspaceId, UUID deviceId) {
        return jdbc.sql("""
                        SELECT workspace_id, device_id, last_ack_seq, last_sync_at
                        FROM fa_sync_device_state
                        WHERE workspace_id = :workspaceId AND device_id = :deviceId
                        """)
                .param("workspaceId", workspaceId)
                .param("deviceId", deviceId)
                .query(this::map)
                .optional();
    }

    /**
     * 原子 ack：只有 cursor 不小于已存 last_ack_seq 才写入。返回新的 last_sync_at；
     * empty 表示这是一次倒退的 cursor（并发场景同样成立）。
     */
    public Optional<Instant> acknowledge(UUID workspaceId, UUID deviceId, long cursor) {
        return jdbc.sql("""
                        INSERT INTO fa_sync_device_state
                            (workspace_id, device_id, last_ack_seq, last_sync_at)
                        VALUES (:workspaceId, :deviceId, :cursor, now())
                        ON CONFLICT (workspace_id, device_id) DO UPDATE
                        SET last_ack_seq = EXCLUDED.last_ack_seq,
                            last_sync_at = now()
                        WHERE fa_sync_device_state.last_ack_seq <= EXCLUDED.last_ack_seq
                        RETURNING last_sync_at
                        """)
                .param("workspaceId", workspaceId)
                .param("deviceId", deviceId)
                .param("cursor", cursor)
                .query(OffsetDateTime.class)
                .optional()
                .map(AccountRepository::toInstant);
    }

    private SyncDeviceState map(ResultSet rs, int rowNum) throws SQLException {
        return new SyncDeviceState(
                rs.getObject("workspace_id", UUID.class),
                rs.getObject("device_id", UUID.class),
                rs.getLong("last_ack_seq"),
                AccountRepository.toInstant(rs.getObject("last_sync_at", OffsetDateTime.class)));
    }
}
