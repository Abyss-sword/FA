package com.fitnessanalyzer.cloud.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fitnessanalyzer.cloud.domain.Account;
import com.fitnessanalyzer.cloud.repository.AuditRepository;
import com.fitnessanalyzer.cloud.web.ApiException;
import com.fitnessanalyzer.cloud.web.dto.AuditDtos.AuditEventResponse;
import com.fitnessanalyzer.cloud.web.dto.PagedResponse;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;

/** Read model for the caller's own audit events. */
@Service
public class AuditQueryService {

    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 100;

    private final AuditRepository repository;
    private final ObjectMapper objectMapper;

    public AuditQueryService(AuditRepository repository, ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectMapper = objectMapper;
    }

    public PagedResponse<AuditEventResponse> page(Account account, Integer limit, Integer offset) {
        int effectiveLimit = limit == null ? DEFAULT_LIMIT : limit;
        int effectiveOffset = offset == null ? 0 : offset;
        if (effectiveLimit < 1 || effectiveLimit > MAX_LIMIT) {
            throw ApiException.validation("limit must be between 1 and " + MAX_LIMIT);
        }
        if (effectiveOffset < 0) {
            throw ApiException.validation("offset must be greater than or equal to 0");
        }
        long total = repository.countForActor(account.id());
        List<AuditEventResponse> items = new ArrayList<>();
        repository.listForActor(account.id(), effectiveLimit, effectiveOffset).forEach(event ->
                items.add(new AuditEventResponse(event.id(), event.action(), event.resourceType(),
                        event.resourceId(), event.workspaceId(), event.outcome(), event.requestId(),
                        parseDetail(event.detail()), event.createdAt())));
        return new PagedResponse<>(items, total, effectiveLimit, effectiveOffset);
    }

    private JsonNode parseDetail(String detail) {
        if (detail == null || detail.isBlank()) {
            return objectMapper.createObjectNode();
        }
        try {
            return objectMapper.readTree(detail);
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            return objectMapper.createObjectNode();
        }
    }
}
