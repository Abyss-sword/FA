package com.fitnessanalyzer.cloud.repository;

import com.fitnessanalyzer.cloud.domain.DeviceSession;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class DeviceSessionRepository {

    private static final String COLUMNS =
            "id, device_id, account_id, workspace_id, idp_sid, subject, state, created_at, "
                    + "last_seen_at, expires_at, revoked_at, reason, issuer\n";

    private final JdbcClient jdbc;

    public DeviceSessionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Idempotent per (device_id, idp_sid): a repeated login returns the existing row. */
    public int insertIfAbsent(UUID id, UUID deviceId, UUID accountId, UUID workspaceId,
            String idpSid, String subject, String issuer, Instant expiresAt) {
        return jdbc.sql("""
                        INSERT INTO fa_device_session
                            (id, device_id, account_id, workspace_id, idp_sid, subject, issuer, state, expires_at)
                        VALUES (:id, :deviceId, :accountId, :workspaceId, :idpSid, :subject, :issuer, 'ACTIVE',
                                :expiresAt)
                        ON CONFLICT (device_id, idp_sid) DO NOTHING
                        """)
                .param("id", id)
                .param("deviceId", deviceId)
                .param("accountId", accountId)
                .param("workspaceId", workspaceId)
                .param("idpSid", idpSid)
                .param("subject", subject)
                .param("issuer", issuer)
                .param("expiresAt", OffsetDateTime.ofInstant(expiresAt, ZoneOffset.UTC))
                .update();
    }

    public Optional<DeviceSession> findById(UUID sessionId) {
        return jdbc.sql("SELECT " + COLUMNS + """
                        FROM fa_device_session
                        WHERE id = :id
                        """)
                .param("id", sessionId)
                .query(this::mapSession)
                .optional();
    }

    public Optional<DeviceSession> findByDeviceAndSid(UUID deviceId, String idpSid) {
        return jdbc.sql("SELECT " + COLUMNS + """
                        FROM fa_device_session
                        WHERE device_id = :deviceId AND idp_sid = :idpSid
                        """)
                .param("deviceId", deviceId)
                .param("idpSid", idpSid)
                .query(this::mapSession)
                .optional();
    }

    /**
     * Resolves the active, unexpired session for a workspace-scoped request from the
     * JWT account plus the client-supplied stable device key. At least one active
     * login session on the device keeps the device usable.
     */
    public Optional<DeviceSession> findActiveByIdentity(UUID accountId,
            UUID workspaceId, String deviceKey, String issuer, String subject, String sid) {
        return jdbc.sql("SELECT s." + COLUMNS.replace(", ", ", s.") + """
                        FROM fa_device_session s
                        JOIN fa_device d ON d.id = s.device_id
                        WHERE s.account_id = :accountId
                          AND s.workspace_id = :workspaceId
                          AND d.account_id = :accountId
                          AND d.device_key = :deviceKey
                          AND d.workspace_id = :workspaceId AND d.state = 'ACTIVE'
                          AND s.issuer = :issuer AND s.subject = :subject AND s.idp_sid = :sid
                          AND EXISTS (SELECT 1 FROM fa_idp_session_guard g WHERE g.issuer=s.issuer
                              AND g.subject=s.subject AND g.sid=s.idp_sid AND g.state='ACTIVE'
                              AND g.device_key=d.device_key AND g.account_id=s.account_id)
                          AND d.deleted_at IS NULL
                          AND s.state = 'ACTIVE'
                          AND s.expires_at > now()
                        ORDER BY s.last_seen_at DESC, s.created_at DESC
                        LIMIT 1
                        """)
                .param("accountId", accountId)
                .param("workspaceId", workspaceId)
                .param("deviceKey", deviceKey)
                .param("issuer", issuer).param("subject", subject).param("sid", sid)
                .query(this::mapSession)
                .optional();
    }

    public List<DeviceSession> listActiveForDevice(UUID deviceId) {
        return jdbc.sql("SELECT " + COLUMNS + """
                        FROM fa_device_session
                        WHERE device_id = :deviceId AND state = 'ACTIVE'
                        ORDER BY created_at, id
                        """)
                .param("deviceId", deviceId)
                .query(this::mapSession)
                .list();
    }

    public List<DeviceSession> listByDevice(UUID deviceId) {
        return jdbc.sql("SELECT " + COLUMNS + """
                        FROM fa_device_session
                        WHERE device_id = :deviceId
                        ORDER BY created_at, id
                        """)
                .param("deviceId", deviceId)
                .query(this::mapSession)
                .list();
    }

    /** Sliding idle expiry: each successfully authenticated request renews the deadline. */
    public int touch(UUID sessionId, Instant expiresAt) {
        return jdbc.sql("""
                        UPDATE fa_device_session
                        SET last_seen_at = now(), expires_at = :expiresAt
                        WHERE id = :id AND state = 'ACTIVE'
                        """)
                .param("id", sessionId)
                .param("expiresAt", OffsetDateTime.ofInstant(expiresAt, ZoneOffset.UTC))
                .update();
    }

    public int revokeAllForDevice(UUID deviceId, String reason) {
        return jdbc.sql("""
                        UPDATE fa_device_session
                        SET state = 'REVOKED', revoked_at = now(), reason = :reason
                        WHERE device_id = :deviceId AND state = 'ACTIVE'
                        """)
                .param("deviceId", deviceId)
                .param("reason", reason)
                .update();
    }

    public int revokeAllForWorkspace(UUID workspaceId, String reason) {
        return jdbc.sql("""
                        UPDATE fa_device_session
                        SET state = 'REVOKED', revoked_at = now(), reason = :reason
                        WHERE workspace_id = :workspaceId AND state = 'ACTIVE'
                        """)
                .param("workspaceId", workspaceId)
                .param("reason", reason)
                .update();
    }

    private DeviceSession mapSession(ResultSet rs, int rowNum) throws SQLException {
        return new DeviceSession(
                rs.getObject("id", UUID.class),
                rs.getObject("device_id", UUID.class),
                rs.getObject("account_id", UUID.class),
                rs.getObject("workspace_id", UUID.class),
                rs.getString("issuer"),
                rs.getString("idp_sid"),
                rs.getString("subject"),
                rs.getString("state"),
                AccountRepository.toInstant(rs.getObject("created_at", OffsetDateTime.class)),
                AccountRepository.toInstant(rs.getObject("last_seen_at", OffsetDateTime.class)),
                AccountRepository.toInstant(rs.getObject("expires_at", OffsetDateTime.class)),
                AccountRepository.toInstant(rs.getObject("revoked_at", OffsetDateTime.class)),
                rs.getString("reason"));
    }
}
