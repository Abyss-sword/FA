package com.fitnessanalyzer.cloud.web;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Aggregate probes only; the reverse proxy never exposes /internal on the public edge. */
@RestController
public class OperationsHealthController {
    private final JdbcClient jdbc;
    public OperationsHealthController(JdbcClient jdbc) {this.jdbc=jdbc;}
    @GetMapping({"/ready","/internal/health"})
    public ResponseEntity<?> readiness() {
        Map<String,Object> result=new LinkedHashMap<>();
        try {
            int pending=jdbc.sql("SELECT count(*) FROM fa_idp_session_guard WHERE state='REVOKING'").query(Integer.class).single();
            int overdue=jdbc.sql("SELECT count(*) FROM fa_idp_session_guard WHERE state='REVOKING' AND updated_at<now()-interval '5 minutes'").query(Integer.class).single();
            int accountPending=jdbc.sql("SELECT count(*) FROM fa_account_operation WHERE state='PENDING'").query(Integer.class).single();
            int accountOverdue=jdbc.sql("SELECT count(*) FROM fa_account_operation WHERE state='PENDING' AND requested_at<now()-interval '5 minutes'").query(Integer.class).single();
            int denied=jdbc.sql("SELECT count(*) FROM fa_audit_event WHERE outcome='DENIED' AND created_at>now()-interval '5 minutes'").query(Integer.class).single();
            boolean healthy=overdue==0 && accountOverdue==0 && denied<100;
            result.put("status",healthy?"UP":"DEGRADED");result.put("database","UP");
            result.put("pendingRevocations",pending);result.put("pendingAccountOperations",accountPending);
            result.put("deniedLastFiveMinutes",denied);
            return ResponseEntity.status(healthy?200:503).body(result);
        } catch(RuntimeException failure) {
            return ResponseEntity.status(503).body(Map.of("status","DOWN","database","unavailable"));
        }
    }
}
