package com.fitnessanalyzer.cloud.service;

import com.fitnessanalyzer.cloud.domain.Account;
import com.fitnessanalyzer.cloud.web.ApiException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Cloud account metadata only. No connection to any desktop business database or filesystem. */
@Service
public class AccountLifecycleService {
    private final JdbcClient jdbc;
    private final KeycloakAdminClient admin;
    private final AuditService audit;
    private final BackupCleanupService backupCleanup;
    private final TransactionTemplate tx;
    public AccountLifecycleService(JdbcClient jdbc,KeycloakAdminClient admin,AuditService audit,
            BackupCleanupService backupCleanup,PlatformTransactionManager manager) {
        this.jdbc=jdbc;this.admin=admin;this.audit=audit;this.backupCleanup=backupCleanup;
        tx=new TransactionTemplate(manager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }
    public static void requireRecentAuthentication(Jwt jwt) {
        Object value=jwt.getClaim("auth_time");
        long now=Instant.now().getEpochSecond();
        if(!(value instanceof Number n) || n.longValue()>now+30 || now-n.longValue()>300)
            throw new ApiException(HttpStatus.FORBIDDEN,"reauthentication_required",
                "Sign in again before this action (authentication must be within five minutes)");
    }
    public Map<String,Object> export(Account account,Jwt jwt) {
        requireRecentAuthentication(jwt);
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("format","fitnessanalyzer-account-metadata-v1");result.put("exportedAt",Instant.now());
        result.put("account",account);
        result.put("identities",rows("SELECT issuer,subject,created_at,last_login_at FROM fa_identity_link WHERE account_id=:id",account.id()));
        result.put("workspaces",rows("SELECT id,client_workspace_id,display_name,state,created_at FROM fa_workspace WHERE owner_account_id=:id",account.id()));
        result.put("devices",rows("SELECT id,workspace_id,name,platform,state,created_at,revoked_at FROM fa_device WHERE account_id=:id",account.id()));
        result.put("sessions",rows("SELECT id,device_id,state,created_at,last_seen_at,expires_at,revoked_at,reason FROM fa_device_session WHERE account_id=:id",account.id()));
        result.put("audit",rows("SELECT action,outcome,resource_type,created_at FROM fa_audit_event WHERE actor_account_id=:id ORDER BY created_at",account.id()));
        result.put("localTrainingData","Stored on your computer; not collected or included in this cloud export");
        audit.recordSuccess(account,"account.export","account",account.id().toString(),null,Map.of());
        return result;
    }
    private List<Map<String,Object>> rows(String sql,UUID id) {
        return jdbc.sql(sql).param("id",id).query().listOfRows();
    }
    public UUID request(Account account,Jwt jwt,String operation) {
        requireRecentAuthentication(jwt);
        UUID receipt=UUID.randomUUID();
        tx.executeWithoutResult(status->{
            jdbc.sql("SELECT id FROM fa_account WHERE id=:id FOR UPDATE").param("id",account.id()).query(UUID.class).single();
            if("DELETE_USER".equals(operation)) jdbc.sql("UPDATE fa_account SET status='DELETING',updated_at=now() WHERE id=:id")
                .param("id",account.id()).update();
            // An auth-time fence also denies old, unregistered browser sessions and refreshed access JWTs.
            jdbc.sql("""
                INSERT INTO fa_account_session_epoch(issuer,subject,revoked_before)
                SELECT issuer,subject,date_trunc('second',now()) FROM fa_identity_link WHERE account_id=:id
                ON CONFLICT(issuer,subject) DO UPDATE SET revoked_before=excluded.revoked_before
                """).param("id",account.id()).update();
            jdbc.sql("UPDATE fa_idp_session_guard SET state='REVOKING',next_retry_at=now() WHERE account_id=:id AND state='ACTIVE'")
                .param("id",account.id()).update();
            jdbc.sql("""
                UPDATE fa_device_session SET state='REVOKING',revoked_at=COALESCE(revoked_at,now()),reason=:reason
                WHERE account_id=:id AND state='ACTIVE'
                """).param("id",account.id()).param("reason",operation).update();
            jdbc.sql("UPDATE fa_device SET state='REVOKING',revoked_at=COALESCE(revoked_at,now()) WHERE account_id=:id AND state='ACTIVE'")
                .param("id",account.id()).update();
            // One operation per linked identity. The initiating receipt is returned to the user.
            var identities=rows("SELECT issuer,subject FROM fa_identity_link WHERE account_id=:id",account.id());
            boolean first=true;
            for(var identity:identities) {
                jdbc.sql("INSERT INTO fa_account_operation(receipt,account_id,issuer,subject,operation) VALUES(:r,:id,:iss,:sub,:op)")
                    .param("r",first?receipt:UUID.randomUUID()).param("id",account.id())
                    .param("iss",identity.get("issuer")).param("sub",identity.get("subject")).param("op",operation).update();
                first=false;
            }
            audit.recordSuccess(account,"DELETE_USER".equals(operation)?"account.deletion.requested":"account.logout_all",
                "account",account.id().toString(),null,Map.of("scope","cloud-metadata-only"));
        });
        processPending();
        return receipt;
    }
    public Map<String,Object> status(UUID receipt) {
        var result=jdbc.sql("""
            SELECT o.operation,o.requested_at,
                CASE WHEN EXISTS(SELECT 1 FROM fa_account_operation p WHERE p.account_id=o.account_id
                    AND p.operation=o.operation AND p.state='PENDING') THEN 'PENDING' ELSE 'DONE' END AS state,
                o.completed_at FROM fa_account_operation o WHERE receipt=:r
            """).param("r",receipt).query().listOfRows().stream().findFirst().orElseThrow(()->ApiException.notFound("Receipt not found"));
        return result;
    }
    @Scheduled(fixedDelayString="${fa.account-operation.retry-delay-ms:30000}")
    public void processPending() {
        var ids=jdbc.sql("SELECT receipt FROM fa_account_operation WHERE state='PENDING' AND next_retry_at<=now() ORDER BY requested_at LIMIT 20")
            .query(UUID.class).list();
        for(UUID receipt:ids) tx.executeWithoutResult(status->{
            var optional=jdbc.sql("SELECT * FROM fa_account_operation WHERE receipt=:r AND state='PENDING' FOR UPDATE SKIP LOCKED")
                .param("r",receipt).query().listOfRows().stream().findFirst();
            if(optional.isEmpty()) return;
            var job=optional.get();UUID accountId=(UUID)job.get("account_id");
            try {
                if("DELETE_USER".equals(job.get("operation"))) admin.deleteUser((String)job.get("subject"));
                else admin.terminateUserSessionsBefore((String)job.get("subject"),
                    toInstant(job.get("requested_at")));
                jdbc.sql("UPDATE fa_account_operation SET state='DONE',completed_at=now(),last_error=NULL WHERE receipt=:r")
                    .param("r",receipt).update();
                if("DELETE_USER".equals(job.get("operation"))) finishDeletion(accountId);
            } catch(KeycloakAdminException failure) {
                jdbc.sql("""
                    UPDATE fa_account_operation SET attempts=attempts+1,last_error=:error,
                    next_retry_at=now()+make_interval(secs=>least(3600,30*(attempts+1))) WHERE receipt=:r
                    """).param("r",receipt).param("error",failure.reason().name()).update();
            }
        });
    }
    private static Instant toInstant(Object value) {
        return value instanceof OffsetDateTime t ? t.toInstant() : ((java.sql.Timestamp)value).toInstant();
    }
    private void finishDeletion(UUID accountId) {
        int pending=jdbc.sql("SELECT count(*) FROM fa_account_operation WHERE account_id=:id AND operation='DELETE_USER' AND state='PENDING'")
            .param("id",accountId).query(Integer.class).single();
        if(pending!=0) return;
        jdbc.sql("UPDATE fa_account SET status='DELETED',email=NULL,display_name='Deleted account',locale=NULL,timezone=NULL,updated_at=now() WHERE id=:id")
            .param("id",accountId).update();
        jdbc.sql("UPDATE fa_identity_link SET email_at_provider=NULL,revoked_at=COALESCE(revoked_at,now()) WHERE account_id=:id")
            .param("id",accountId).update();
        jdbc.sql("UPDATE fa_workspace SET state='DELETED',display_name='Deleted workspace',client_workspace_id='deleted-'||id::text,deleted_at=now() WHERE owner_account_id=:id")
            .param("id",accountId).update();
        jdbc.sql("UPDATE fa_workspace_membership SET state='REVOKED',deleted_at=now() WHERE account_id=:id")
            .param("id",accountId).update();
        jdbc.sql("UPDATE fa_device SET state='REVOKED',name='Deleted device',deleted_at=now() WHERE account_id=:id")
            .param("id",accountId).update();
        jdbc.sql("UPDATE fa_idp_session_guard SET state='REVOKED',last_error=NULL WHERE account_id=:id")
            .param("id",accountId).update();
        jdbc.sql("UPDATE fa_device_session SET state='REVOKED',revoked_at=COALESCE(revoked_at,now()),reason='ACCOUNT_DELETED' WHERE account_id=:id")
            .param("id",accountId).update();
        // 3.5-A：为该账号各工作区的非 DELETED 备份入队异步删除任务，并撤销恢复密钥信封。
        // 幂等、无外部调用；对象删除由定时清理任务带重试执行，不阻塞注销主流程。
        backupCleanup.enqueueForAccount(accountId,"ACCOUNT_DELETE");
    }
}