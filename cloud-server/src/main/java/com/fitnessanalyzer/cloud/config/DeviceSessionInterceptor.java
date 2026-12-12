package com.fitnessanalyzer.cloud.config;

import com.fitnessanalyzer.cloud.domain.Account;
import com.fitnessanalyzer.cloud.service.AccountService;
import com.fitnessanalyzer.cloud.service.DeviceSessionService;
import com.fitnessanalyzer.cloud.service.IdpSession;
import com.fitnessanalyzer.cloud.repository.IdpSessionGuardRepository;
import com.fitnessanalyzer.cloud.web.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;

/**
 * Requires a real, active device session on every workspace-scoped request.
 *
 * <p>The JWT proves the account; the stable {@code X-Device-Key} header identifies
 * the device; the database proves that at least one IdP login session for that
 * device is still ACTIVE and not idle-expired. Missing/revoked/expired sessions get
 * 403 {@code device_not_active}. Account-level endpoints (account queries, workspace
 * registration) and the device bootstrap endpoints are outside this pattern.</p>
 */
@Component
public class DeviceSessionInterceptor implements HandlerInterceptor {

    public static final String SESSION_ATTRIBUTE = "fa.deviceSession";

    private static final Pattern DEVICE_REGISTRATION =
            Pattern.compile("^/v1/workspaces/[^/]+/devices/?$");
    private static final Pattern DEVICE_REVOCATION =
            Pattern.compile("^/v1/workspaces/[^/]+/devices/[^/]+/?$");

    private final AccountService accountService;
    private final DeviceSessionService deviceSessionService;
    private final IdpSessionGuardRepository guards;

    public DeviceSessionInterceptor(AccountService accountService,
            DeviceSessionService deviceSessionService, IdpSessionGuardRepository guards) {
        this.accountService = accountService;
        this.deviceSessionService = deviceSessionService;
        this.guards = guards;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response,
            Object handler) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof JwtAuthenticationToken token)) return true;
        Jwt jwt = token.getToken();
        IdpSession idp = IdpSession.from(jwt);
        // Every account/bootstrap/workspace API rejects missing or tombstoned sids.
        // A fresh browser login can read account data and bootstrap a new device.
        if (!idp.complete() || guards.blocked(idp) || guards.invalidatedByLogout(idp,jwt.getClaim("auth_time")))
            throw ApiException.deviceNotActive();
        String method = request.getMethod();
        String path = request.getRequestURI();
        // Bootstrap endpoints: registration creates the first session; revocation must
        // stay callable after revocation so retries are idempotent and recoverable.
        if ("POST".equals(method) && DEVICE_REGISTRATION.matcher(path).matches()) {
            return true;
        }
        if ("DELETE".equals(method) && DEVICE_REVOCATION.matcher(path).matches()) {
            return true;
        }
        Object variables = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
        if (!(variables instanceof Map<?, ?> mapped)) {
            return true;
        }
        Object rawWorkspaceId = mapped.get("workspaceId");
        if (rawWorkspaceId == null) {
            return true;
        }
        UUID workspaceId;
        try {
            workspaceId = UUID.fromString(String.valueOf(rawWorkspaceId));
        } catch (IllegalArgumentException invalidId) {
            // Let the MVC argument resolver return the existing 400 invalid_request.
            return true;
        }
        Account account = accountService.authenticate(jwt);
        var session = deviceSessionService.enforce(account, workspaceId,
                request.getHeader(DeviceSessionService.DEVICE_KEY_HEADER), idp);
        if (session != null) {
            request.setAttribute(SESSION_ATTRIBUTE, session);
        }
        return true;
    }
}
