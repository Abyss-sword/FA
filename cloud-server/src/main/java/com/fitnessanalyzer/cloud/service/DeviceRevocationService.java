package com.fitnessanalyzer.cloud.service;

import com.fitnessanalyzer.cloud.domain.Account;
import com.fitnessanalyzer.cloud.repository.DeviceRepository;
import com.fitnessanalyzer.cloud.repository.IdpSessionGuardRepository;
import com.fitnessanalyzer.cloud.web.ApiException;
import java.util.Map;
import java.util.UUID;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Commit denial before HTTP. Durable outbox retries survive crashes and partial IdP failures. */
@Service
public class DeviceRevocationService {
    private final IdpSessionGuardRepository guards;
    private final DeviceRepository devices;
    private final KeycloakAdminClient admin;
    private final AuditService audit;
    private final TransactionTemplate tx;

    public DeviceRevocationService(IdpSessionGuardRepository guards, DeviceRepository devices,
            KeycloakAdminClient admin, AuditService audit, PlatformTransactionManager manager) {
        this.guards=guards; this.devices=devices; this.admin=admin; this.audit=audit;
        tx=new TransactionTemplate(manager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** @return true when this call started the revocation (false for an idempotent repeat). */
    public boolean begin(Account account, UUID workspace, UUID device) {
        Boolean[] transitioned = {false};
        tx.executeWithoutResult(status -> {
            guards.lockAccount(account.id());
            devices.findByIdAndWorkspaceForUpdate(device,workspace)
                .orElseThrow(()->ApiException.notFound("Device not found"));
            transitioned[0] = guards.enqueueDevice(device) > 0;
            audit.recordSuccess(account,"device.revoke.requested","device",device.toString(),workspace,
                Map.of("state","REVOKING","transitioned",transitioned[0]));
        });
        return transitioned[0];
    }

    public void process(UUID device) {
        for (var p : guards.pending(device)) {
            processOne(p);
        }
    }

    public void revokeCurrent(Account account,IdpSession idp) {
        tx.executeWithoutResult(status->{
            guards.lockAccount(account.id());guards.revokeIdentity(account.id(),idp);
        });
        processOne(new IdpSessionGuardRepository.Pending(idp.issuer(),idp.subject(),idp.idpSid()));
    }

    private void processOne(IdpSessionGuardRepository.Pending p) {
        tx.executeWithoutResult(status -> {
                if (!guards.lockPending(p)) return;
                try {
                    if (!admin.isConfigured()) {
                        guards.failed(p,"ADMIN_NOT_CONFIGURED");
                        return;
                    }
                    admin.terminateSession(p.sid()); // 404 is already converged
                    guards.completed(p);
                } catch (KeycloakAdminException failure) {
                    guards.failed(p,failure.reason().name());
                }
        });
    }

    @Scheduled(fixedDelayString="${fa.device-session.retry-delay-ms:30000}")
    public void retryPending() { process(null); }
}