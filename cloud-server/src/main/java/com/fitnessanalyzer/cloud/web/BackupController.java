package com.fitnessanalyzer.cloud.web;

import com.fitnessanalyzer.cloud.config.DeviceSessionInterceptor;
import com.fitnessanalyzer.cloud.domain.Account;
import com.fitnessanalyzer.cloud.domain.DeviceSession;
import com.fitnessanalyzer.cloud.service.AccountService;
import com.fitnessanalyzer.cloud.service.BackupService;
import com.fitnessanalyzer.cloud.service.BackupService.BackupChunkContent;
import com.fitnessanalyzer.cloud.service.BackupService.CreateUploadOutcome;
import com.fitnessanalyzer.cloud.service.BackupService.DownloadContent;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.BackupDetail;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.BackupListResponse;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.ChunkUploadResponse;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.CommitRequest;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.CommitResponse;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.CreateUploadRequest;
import com.fitnessanalyzer.cloud.web.dto.BackupDtos.UploadProgressResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.io.IOException;
import java.net.URI;
import java.util.UUID;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

/**
 * 加密云备份 REST（/v1/workspaces/{workspaceId}/backups）。
 *
 * <p>workspaceId 只是资源标识；授权由 {@link BackupService} 通过 OWNER membership +
 * cloud_backup 权益解析。设备会话由 {@link DeviceSessionInterceptor} 校验。</p>
 */
@RestController
@RequestMapping("/v1/workspaces/{workspaceId}/backups")
public class BackupController {

    private final AccountService accountService;
    private final BackupService backupService;

    public BackupController(AccountService accountService, BackupService backupService) {
        this.accountService = accountService;
        this.backupService = backupService;
    }

    /** 创建上传会话：新建 201，幂等重试 200，清单字段冲突 409。 */
    @PostMapping("/uploads")
    public ResponseEntity<UploadProgressResponse> createUpload(@AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID workspaceId, HttpServletRequest request,
            @Valid @RequestBody CreateUploadRequest body) {
        Account account = accountService.authenticate(jwt);
        CreateUploadOutcome outcome = backupService.createUpload(account, workspaceId,
                deviceId(request), body);
        ResponseEntity.BodyBuilder builder = ResponseEntity
                .status(outcome.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .location(URI.create("/v1/workspaces/" + workspaceId + "/backups/uploads/"
                        + outcome.upload().uploadId()));
        return builder.body(outcome.upload());
    }

    /** 分块上传：原始 application/octet-stream + X-Chunk-SHA256。 */
    @PutMapping(path = "/uploads/{uploadId}/chunks/{chunkIndex}",
            consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    public ChunkUploadResponse uploadChunk(@AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID workspaceId, @PathVariable UUID uploadId,
            @PathVariable int chunkIndex,
            @RequestHeader(value = "X-Chunk-SHA256", required = false) String chunkSha256,
            HttpServletRequest request) throws IOException {
        Account account = accountService.authenticate(jwt);
        return backupService.uploadChunk(account, workspaceId, uploadId, chunkIndex, chunkSha256,
                request.getInputStream(), request.getContentLengthLong());
    }

    @GetMapping("/uploads/{uploadId}")
    public UploadProgressResponse uploadProgress(@AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID workspaceId, @PathVariable UUID uploadId) {
        Account account = accountService.authenticate(jwt);
        return backupService.uploadProgress(account, workspaceId, uploadId);
    }

    @PostMapping("/uploads/{uploadId}/commit")
    public CommitResponse commit(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID workspaceId,
            @PathVariable UUID uploadId, @Valid @RequestBody CommitRequest body) {
        Account account = accountService.authenticate(jwt);
        return backupService.commit(account, workspaceId, uploadId, body);
    }

    @DeleteMapping("/uploads/{uploadId}")
    public ResponseEntity<Void> cancelUpload(@AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID workspaceId, @PathVariable UUID uploadId) {
        Account account = accountService.authenticate(jwt);
        backupService.cancelUpload(account, workspaceId, uploadId);
        return ResponseEntity.noContent().build();
    }

    /** 历史列表：仅 COMMITTED，created_at DESC，cursor 为 base64url(createdAt|id)。 */
    @GetMapping
    public BackupListResponse list(@AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID workspaceId,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) String cursor) {
        Account account = accountService.authenticate(jwt);
        return backupService.list(account, workspaceId, limit, cursor);
    }

    @GetMapping("/{backupId}")
    public BackupDetail get(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID workspaceId,
            @PathVariable UUID backupId) {
        Account account = accountService.authenticate(jwt);
        return backupService.get(account, workspaceId, backupId);
    }

    /** 单分块下载：原始字节 + X-Chunk-SHA256 + Content-Length + no-store。 */
    @GetMapping("/{backupId}/chunks/{chunkIndex}")
    public ResponseEntity<InputStreamResource> downloadChunk(@AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID workspaceId, @PathVariable UUID backupId,
            @PathVariable int chunkIndex) {
        Account account = accountService.authenticate(jwt);
        BackupChunkContent content = backupService.openChunk(account, workspaceId, backupId,
                chunkIndex);
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .contentLength(content.object().ciphertextBytes())
                .header("X-Chunk-SHA256", content.object().sha256())
                .cacheControl(CacheControl.noStore())
                .body(new InputStreamResource(content.stream()));
    }

    /** 完整容器流：顺序拼接全部分块，服务端不把整个备份读入内存。 */
    @GetMapping("/{backupId}/download")
    public ResponseEntity<StreamingResponseBody> download(@AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID workspaceId, @PathVariable UUID backupId) {
        Account account = accountService.authenticate(jwt);
        DownloadContent content = backupService.openDownload(account, workspaceId, backupId);
        StreamingResponseBody body = output -> backupService.writeDownload(content, output);
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .contentLength(content.totalBytes())
                .cacheControl(CacheControl.noStore())
                .body(body);
    }

    /** 删除备份：立即 DELETING（历史/下载不可见）+ 异步删除任务；重复删除幂等。 */
    @DeleteMapping("/{backupId}")
    public ResponseEntity<Void> delete(@AuthenticationPrincipal Jwt jwt,
            @PathVariable UUID workspaceId, @PathVariable UUID backupId) {
        Account account = accountService.authenticate(jwt);
        backupService.delete(account, workspaceId, backupId);
        return ResponseEntity.noContent().build();
    }

    private static UUID deviceId(HttpServletRequest request) {
        Object value = request.getAttribute(DeviceSessionInterceptor.SESSION_ATTRIBUTE);
        return value instanceof DeviceSession session ? session.deviceId() : null;
    }
}
