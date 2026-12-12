package com.fitnessanalyzer.cloud.repository;

import com.fitnessanalyzer.cloud.service.IdpSession;
import com.fitnessanalyzer.cloud.web.ApiException;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** A sid is bound once to one account/device key. Revocation tombstones never expire. */
@Repository
public class IdpSessionGuardRepository {
    private final JdbcClient jdbc;
    public IdpSessionGuardRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    public void lockAccount(UUID accountId) {
        String status=jdbc.sql("SELECT status FROM fa_account WHERE id=:id FOR UPDATE")
            .param("id",accountId).query(String.class).optional().orElse("");
        if(!"ACTIVE".equals(status)) throw ApiException.forbidden("Account is disabled");
    }

    public void bind(UUID accountId, IdpSession idp, String deviceKey) {
        jdbc.sql("""
            INSERT INTO fa_idp_session_guard(issuer,subject,sid,account_id,device_key,state)
            VALUES(:iss,:sub,:sid,:account,:key,'ACTIVE') ON CONFLICT DO NOTHING
            """) .param("iss",idp.issuer()).param("sub",idp.subject()).param("sid",idp.idpSid())
            .param("account",accountId).param("key",deviceKey).update();
        var allowed = jdbc.sql("""
            SELECT count(*) FROM fa_idp_session_guard WHERE issuer=:iss AND subject=:sub
            AND sid=:sid AND account_id=:account AND device_key=:key AND state='ACTIVE'
            """).param("iss",idp.issuer()).param("sub",idp.subject()).param("sid",idp.idpSid())
            .param("account",accountId).param("key",deviceKey).query(Integer.class).single();
        if (allowed != 1) throw ApiException.deviceNotActive();
    }

    public boolean blocked(IdpSession idp) {
        return jdbc.sql("""
            SELECT count(*) FROM fa_idp_session_guard
            WHERE issuer=:iss AND subject=:sub AND sid=:sid AND state <> 'ACTIVE'
            """).param("iss",idp.issuer()).param("sub",idp.subject()).param("sid",idp.idpSid())
            .query(Integer.class).single() > 0;
    }

    public boolean invalidatedByLogout(IdpSession idp,Object authTime) {
        long authenticatedAt=authTime instanceof Number n?n.longValue():0;
        return jdbc.sql("""
            SELECT count(*) FROM fa_account_session_epoch WHERE issuer=:iss AND subject=:sub
            AND extract(epoch FROM revoked_before)>=:auth
            """).param("iss",idp.issuer()).param("sub",idp.subject()).param("auth",authenticatedAt)
            .query(Integer.class).single()>0;
    }

    /** @return number of ACTIVE guard rows that started REVOKING in this call (0 = idempotent repeat). */
    public int enqueueDevice(UUID deviceId) {
        int transitioned = jdbc.sql("""
            UPDATE fa_idp_session_guard g SET state='REVOKING', next_retry_at=now(), updated_at=now()
            FROM fa_device_session s WHERE s.device_id=:id AND g.issuer=s.issuer
            AND g.subject=s.subject AND g.sid=s.idp_sid AND g.state='ACTIVE'
            """).param("id",deviceId).update();
        jdbc.sql("""
            UPDATE fa_device_session SET state='REVOKING',revoked_at=COALESCE(revoked_at,now()),
            reason='DEVICE_REVOKED' WHERE device_id=:id AND state='ACTIVE'
            """).param("id",deviceId).update();
        jdbc.sql("""
            UPDATE fa_device SET state='REVOKING',revoked_at=COALESCE(revoked_at,now()),updated_at=now()
            WHERE id=:id AND state='ACTIVE'
            """).param("id",deviceId).update();
        finishDevices();
        return transitioned;
    }

    public void revokeIdentity(UUID accountId,IdpSession idp) {
        jdbc.sql("""
            INSERT INTO fa_idp_session_guard(issuer,subject,sid,account_id,device_key,state)
            VALUES(:iss,:sub,:sid,:account,'unregistered','REVOKING')
            ON CONFLICT(issuer,subject,sid) DO UPDATE SET state='REVOKING',next_retry_at=now()
            WHERE fa_idp_session_guard.state='ACTIVE'
            """).param("iss",idp.issuer()).param("sub",idp.subject()).param("sid",idp.idpSid())
            .param("account",accountId).update();
        jdbc.sql("""
            UPDATE fa_device_session SET state='REVOKING',revoked_at=COALESCE(revoked_at,now()),
            reason='SESSION_SIGN_OUT' WHERE issuer=:iss AND subject=:sub AND idp_sid=:sid AND state='ACTIVE'
            """).param("iss",idp.issuer()).param("sub",idp.subject()).param("sid",idp.idpSid()).update();
    }

    public record Pending(String issuer, String subject, String sid) {}
    public List<Pending> pending(UUID deviceId) {
        String scope = deviceId == null ? " AND next_retry_at <= now()" : """
            AND EXISTS (SELECT 1 FROM fa_device_session s WHERE s.device_id=:device
            AND s.issuer=g.issuer AND s.subject=g.subject AND s.idp_sid=g.sid)
            """;
        var q = jdbc.sql("SELECT issuer,subject,sid FROM fa_idp_session_guard g WHERE state='REVOKING'"
            + scope + " ORDER BY next_retry_at LIMIT 50");
        if(deviceId != null) q.param("device",deviceId);
        return q.query((rs,n)->new Pending(rs.getString(1),rs.getString(2),rs.getString(3))).list();
    }

    public boolean lockPending(Pending p) {
        return jdbc.sql("""
            SELECT sid FROM fa_idp_session_guard WHERE issuer=:iss AND subject=:sub
            AND sid=:sid AND state='REVOKING' FOR UPDATE SKIP LOCKED
            """).param("iss",p.issuer()).param("sub",p.subject()).param("sid",p.sid())
            .query(String.class).optional().isPresent();
    }

    public void completed(Pending p) {
        jdbc.sql("""
            UPDATE fa_idp_session_guard SET state='REVOKED',last_error=NULL,updated_at=now()
            WHERE issuer=:iss AND subject=:sub AND sid=:sid
            """).param("iss",p.issuer()).param("sub",p.subject()).param("sid",p.sid()).update();
        jdbc.sql("""
            UPDATE fa_device_session SET state='REVOKED',revoked_at=COALESCE(revoked_at,now()),
            reason=COALESCE(reason,'DEVICE_REVOKED') WHERE issuer=:iss AND subject=:sub AND idp_sid=:sid
            """).param("iss",p.issuer()).param("sub",p.subject()).param("sid",p.sid()).update();
        finishDevices();
    }

    public void failed(Pending p, String reason) {
        jdbc.sql("""
            UPDATE fa_idp_session_guard SET attempts=attempts+1,last_error=:error,updated_at=now(),
            next_retry_at=now()+make_interval(secs => least(3600,30*(attempts+1)))
            WHERE issuer=:iss AND subject=:sub AND sid=:sid
            """).param("iss",p.issuer()).param("sub",p.subject()).param("sid",p.sid())
            .param("error",reason).update();
    }

    private void finishDevices() {
        jdbc.sql("""
            UPDATE fa_device d SET state='REVOKED',updated_at=now(),revision=revision+1
            WHERE state='REVOKING' AND NOT EXISTS (SELECT 1 FROM fa_device_session s
            WHERE s.device_id=d.id AND s.state IN ('ACTIVE','REVOKING'))
            """).update();
    }
}