package com.fitnessanalyzer.cloud.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fitnessanalyzer.cloud.config.RequestIdFilter;
import com.fitnessanalyzer.cloud.domain.Account;
import com.fitnessanalyzer.cloud.repository.AuditRepository;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Writes append-only audit events. Detail is allow-listed and sanitized: tokens, passwords,
 * emails and arbitrary request bodies are never persisted.
 */
@Service
public class AuditService {

    private static final Logger log = LoggerFactory.getLogger(AuditService.class);
    private static final Pattern SAFE_KEY = Pattern.compile("^[A-Za-z][A-Za-z0-9._]{0,40}$");
    private static final Pattern SENSITIVE_KEY =
            Pattern.compile("(?i).*(password|token|secret|authorization|email|subject|refresh).*");
    private static final int MAX_VALUE_LENGTH = 160;
    private static final int MAX_COLLECTION_SIZE = 20;

    private final AuditRepository repository;
    private final ObjectMapper objectMapper;

    public AuditService(AuditRepository repository, ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectMapper = objectMapper;
    }

    /** Joins the caller's transaction so a successful business write and its audit record commit together. */
    @Transactional
    public void recordSuccess(Account actor, String action, String resourceType, String resourceId,
            UUID workspaceId, Map<String, Object> detail) {
        write(actor, action, resourceType, resourceId, workspaceId, "SUCCESS", detail);
    }

    /**
     * Records denied/failed attempts in a separate transaction before the caller throws, so the
     * security evidence survives the business transaction rollback.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordDenied(Account actor, String action, String resourceType, String resourceId,
            UUID workspaceId, Map<String, Object> detail) {
        write(actor, action, resourceType, resourceId, workspaceId, "DENIED", detail);
    }

    /** 记录后台清理等失败；独立事务，失败不会回滚业务状态。 */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordFailure(Account actor, String action, String resourceType, String resourceId,
            UUID workspaceId, Map<String, Object> detail) {
        write(actor, action, resourceType, resourceId, workspaceId, "FAILURE", detail);
    }

    private void write(Account actor, String action, String resourceType, String resourceId,
            UUID workspaceId, String outcome, Map<String, Object> detail) {
        try {
            String sanitized = objectMapper.writeValueAsString(sanitize(detail));
            repository.insert(UUID.randomUUID(),
                    actor == null ? null : actor.id(),
                    truncate(action, 120),
                    truncate(resourceType, 64),
                    resourceId == null ? null : truncate(resourceId, 200),
                    workspaceId,
                    outcome,
                    currentRequestId(),
                    sanitized);
        } catch (RuntimeException | com.fasterxml.jackson.core.JsonProcessingException ex) {
            // Auditing must never turn an authorization decision into a 500; log without secrets.
            log.warn("Unable to write audit event action={} outcome={} ({})", action, outcome,
                    ex.getClass().getSimpleName());
        }
    }

    private static Map<String, Object> sanitize(Map<String, Object> detail) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (detail == null) {
            return result;
        }
        detail.forEach((key, value) -> {
            if (key == null || !SAFE_KEY.matcher(key).matches()) {
                return;
            }
            if (SENSITIVE_KEY.matcher(key).matches()) {
                result.put(key, "[REDACTED]");
                return;
            }
            result.put(key, sanitizeValue(value));
        });
        return result;
    }

    private static Object sanitizeValue(Object value) {
        if (value == null || value instanceof Number || value instanceof Boolean) {
            return value;
        }
        if (value instanceof Collection<?> collection) {
            List<Object> values = new ArrayList<>();
            for (Object item : collection) {
                if (values.size() >= MAX_COLLECTION_SIZE) {
                    break;
                }
                values.add(item == null ? null : truncate(String.valueOf(item), MAX_VALUE_LENGTH));
            }
            return values;
        }
        return truncate(String.valueOf(value), MAX_VALUE_LENGTH);
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static String currentRequestId() {
        RequestAttributes attributes = RequestContextHolder.getRequestAttributes();
        if (attributes instanceof ServletRequestAttributes servletAttributes) {
            HttpServletRequest request = servletAttributes.getRequest();
            return RequestIdFilter.requestId(request);
        }
        return null;
    }
}