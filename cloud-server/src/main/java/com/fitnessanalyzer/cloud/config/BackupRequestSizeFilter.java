package com.fitnessanalyzer.cloud.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fitnessanalyzer.cloud.backup.BackupProperties;
import com.fitnessanalyzer.cloud.sync.SyncProperties;
import com.fitnessanalyzer.cloud.web.ErrorResponses;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.regex.Pattern;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 请求体上限：备份分块 PUT 最多 4 MiB（服务端另按上传会话的 chunkSize 精确限制），备份 JSON
 * 最多 256 KiB，3.5-B sync JSON（push/ack）最多 1 MiB。这里提前拒绝声明超限的请求。
 *
 * <p>边界：只检查 Content-Length；无 Content-Length 的分块传输不在本过滤器拦截范围内，
 * sync service 仍会逐条校验 payload 长度与批量条数。</p>
 */
@Component
@Order(-90)
public class BackupRequestSizeFilter extends OncePerRequestFilter {

    private static final Pattern CHUNK_UPLOAD =
            Pattern.compile("^/v1/workspaces/[^/]+/backups/uploads/[^/]+/chunks/\\d+$");
    private static final Pattern SYNC_JSON =
            Pattern.compile("^/v1/workspaces/[^/]+/sync/(push|ack)/?$");

    private final BackupProperties properties;
    private final SyncProperties syncProperties;
    private final ObjectMapper objectMapper;

    public BackupRequestSizeFilter(BackupProperties properties, SyncProperties syncProperties,
            ObjectMapper objectMapper) {
        this.properties = properties;
        this.syncProperties = syncProperties;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        Limit limit = limitFor(request);
        long declared = request.getContentLengthLong();
        if (limit.bytes() > 0 && declared > limit.bytes()) {
            ErrorResponses.writeJson(response, RequestIdFilter.requestId(request),
                    limit.status(), limit.code(), limit.message(), objectMapper);
            return;
        }
        filterChain.doFilter(request, response);
    }

    private Limit limitFor(HttpServletRequest request) {
        String method = request.getMethod();
        String path = request.getRequestURI();
        if (!path.startsWith("/v1/workspaces/")) {
            return Limit.none();
        }
        if ("PUT".equals(method) && CHUNK_UPLOAD.matcher(path).matches()) {
            return new Limit(properties.maxChunkBodyBytes(), HttpStatus.BAD_REQUEST,
                    "invalid_request", "Request body is too large");
        }
        if ("POST".equals(method) && SYNC_JSON.matcher(path).matches()) {
            return new Limit(syncProperties.validatedMaxRequestBytes(),
                    HttpStatus.PAYLOAD_TOO_LARGE, "payload_too_large",
                    "Sync request body must be at most 1 MiB");
        }
        boolean backupJson = path.contains("/backups") || path.contains("/backup-keys");
        if (backupJson && ("POST".equals(method) || "PUT".equals(method))) {
            return new Limit(properties.getMaxJsonRequestBytes(), HttpStatus.BAD_REQUEST,
                    "invalid_request", "Request body is too large");
        }
        return Limit.none();
    }

    private record Limit(long bytes, HttpStatus status, String code, String message) {
        static Limit none() {
            return new Limit(-1, HttpStatus.BAD_REQUEST, "invalid_request",
                    "Request body is too large");
        }
    }
}
