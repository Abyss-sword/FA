package com.fitnessanalyzer.cloud.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fitnessanalyzer.cloud.config.RequestIdFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.web.access.AccessDeniedHandler;

/** 403 JSON for authenticated callers that are not allowed to perform the operation. */
public class JsonAccessDeniedHandler implements AccessDeniedHandler {

    private final ObjectMapper objectMapper;

    public JsonAccessDeniedHandler(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public void handle(HttpServletRequest request, HttpServletResponse response,
            AccessDeniedException accessDeniedException) throws IOException {
        ErrorResponses.writeJson(response, RequestIdFilter.requestId(request), HttpStatus.FORBIDDEN,
                "forbidden", "Access is denied", objectMapper);
    }
}
