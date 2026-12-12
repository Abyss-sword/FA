package com.fitnessanalyzer.cloud.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;

/** Writes the unified error body for exceptions raised inside the security filter chain. */
public final class ErrorResponses {

    private ErrorResponses() {
    }

    public static void writeJson(HttpServletResponse response, String requestId, HttpStatus status,
            String code, String message, ObjectMapper objectMapper) throws IOException {
        if (response.isCommitted()) {
            return;
        }
        response.resetBuffer();
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setHeader("Cache-Control", "no-store");
        objectMapper.writeValue(response.getOutputStream(), new ApiError(code, message, requestId));
    }
}
