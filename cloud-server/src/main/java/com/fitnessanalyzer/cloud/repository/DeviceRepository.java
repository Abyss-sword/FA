package com.fitnessanalyzer.cloud.repository;

import com.fitnessanalyzer.cloud.domain.Device;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class DeviceRepository {

    private static final String COLUMNS =
            "id, workspace_id, account_id, device_key, name, platform, state, created_at, revoked_at\n";

    private final JdbcClient jdbc;

    public DeviceRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * Inserts a device unless (account_id, device_key) already exists (partial unique
     * index). Returns the number of inserted rows so callers can implement idempotent
     * registration without relying on exception control flow.
     */
    public int insertIfAbsent(UUID id, UUID workspaceId, UUID accountId, String deviceKey,
            String name, String platform) {
        return jdbc.sql("""
                        INSERT INTO fa_device
                            (id, workspace_id, account_id, device_key, name, platform, state)
                        VALUES (:id, :workspaceId, :accountId, :deviceKey, :name, :platform, 'ACTIVE')
                        ON CONFLICT (account_id, workspace_id, device_key) WHERE deleted_at IS NULL DO NOTHING
                        """)
                .param("id", id)
                .param("workspaceId", workspaceId)
                .param("accountId", accountId)
                .param("deviceKey", deviceKey)
                .param("name", name)
                .param("platform", platform)
                .update();
    }

    public int updateMetadata(UUID deviceId, String name, String platform) {
        return jdbc.sql("""
                        UPDATE fa_device
                        SET name = :name, platform = :platform, updated_at = now()
                        WHERE id = :id AND deleted_at IS NULL
                        """)
                .param("id", deviceId)
                .param("name", name)
                .param("platform", platform)
                .update();
    }

    public List<Device> listByWorkspace(UUID workspaceId) {
        return jdbc.sql("SELECT " + COLUMNS + """
                        FROM fa_device
                        WHERE workspace_id = :workspaceId AND deleted_at IS NULL
                        ORDER BY created_at DESC, id
                        """)
                .param("workspaceId", workspaceId)
                .query(this::mapDevice)
                .list();
    }

    public Optional<Device> findByIdAndWorkspace(UUID deviceId, UUID workspaceId) {
        return jdbc.sql("SELECT " + COLUMNS + """
                        FROM fa_device
                        WHERE id = :id AND workspace_id = :workspaceId AND deleted_at IS NULL
                        """)
                .param("id", deviceId)
                .param("workspaceId", workspaceId)
                .query(this::mapDevice)
                .optional();
    }

    /** Locks the device row so concurrent revocations serialize (one side effect). */
    public Optional<Device> findByIdAndWorkspaceForUpdate(UUID deviceId, UUID workspaceId) {
        return jdbc.sql("SELECT " + COLUMNS + """
                        FROM fa_device
                        WHERE id = :id AND workspace_id = :workspaceId AND deleted_at IS NULL
                        FOR UPDATE
                        """)
                .param("id", deviceId)
                .param("workspaceId", workspaceId)
                .query(this::mapDevice)
                .optional();
    }

    public Optional<Device> findByAccountAndDeviceKey(UUID accountId, UUID workspaceId, String deviceKey) {
        return jdbc.sql("SELECT " + COLUMNS + """
                        FROM fa_device
                        WHERE account_id = :accountId AND workspace_id = :workspaceId AND device_key = :deviceKey
                          AND deleted_at IS NULL
                        """)
                .param("accountId", accountId)
                .param("workspaceId", workspaceId)
                .param("deviceKey", deviceKey)
                .query(this::mapDevice)
                .optional();
    }

    public int revoke(UUID deviceId, UUID workspaceId) {
        return jdbc.sql("""
                        UPDATE fa_device
                        SET state = 'REVOKED',
                            revoked_at = COALESCE(revoked_at, now()),
                            revision = revision + 1,
                            updated_at = now()
                        WHERE id = :id AND workspace_id = :workspaceId AND state = 'ACTIVE'
                        """)
                .param("id", deviceId)
                .param("workspaceId", workspaceId)
                .update();
    }

    /** Explicit re-registration after revocation with a fresh IdP login session. */
    public int reactivate(UUID deviceId, UUID workspaceId, String name, String platform) {
        return jdbc.sql("""
                        UPDATE fa_device
                        SET state = 'ACTIVE',
                            revoked_at = NULL,
                            name = :name,
                            platform = :platform,
                            revision = revision + 1,
                            updated_at = now()
                        WHERE id = :id AND workspace_id = :workspaceId AND state = 'REVOKED'
                        """)
                .param("id", deviceId)
                .param("workspaceId", workspaceId)
                .param("name", name)
                .param("platform", platform)
                .update();
    }

    public void revokeAllForWorkspace(UUID workspaceId) {
        jdbc.sql("""
                        UPDATE fa_device
                        SET state = 'REVOKED', revoked_at = now(), revision = revision + 1, updated_at = now()
                        WHERE workspace_id = :workspaceId AND state = 'ACTIVE' AND deleted_at IS NULL
                        """)
                .param("workspaceId", workspaceId)
                .update();
    }

    private Device mapDevice(ResultSet rs, int rowNum) throws SQLException {
        return new Device(
                rs.getObject("id", UUID.class),
                rs.getObject("workspace_id", UUID.class),
                rs.getObject("account_id", UUID.class),
                rs.getString("device_key"),
                rs.getString("name"),
                rs.getString("platform"),
                rs.getString("state"),
                AccountRepository.toInstant(rs.getObject("created_at", OffsetDateTime.class)),
                AccountRepository.toInstant(rs.getObject("revoked_at", OffsetDateTime.class)));
    }
}
