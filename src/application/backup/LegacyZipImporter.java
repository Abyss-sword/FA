package application.backup;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 旧版 ZIP 备份的受控导入（3.5-A）。
 *
 * <p>旧 ZIP 只作为恢复来源，不再作为新备份格式。导入时只读解析、严格限制条目数/
 * 单文件/总量/压缩比、拒绝路径穿越；只抽取数据库与照片，其它历史文件忽略并记录数量。
 * 抽取完成后生成内部清单并交给 {@link BackupIntegrityVerifier} 走同一套校验/迁移演练/
 * 恢复协调器，绝不直接覆盖当前工作区。</p>
 */
public final class LegacyZipImporter {

    private static final int BUFFER = 64 * 1024;
    private static final int MAX_ENTRIES = 10_000;
    private static final long MAX_SINGLE_FILE_BYTES = 2L * 1024L * 1024L * 1024L;
    private static final long MAX_TOTAL_BYTES = 80L * 1024L * 1024L * 1024L;

    public record Result(BackupArchiveCodec.ExtractedBackup extracted, int ignoredEntries) {
    }

    public Result importZip(Path zipFile, Path outputDir, BackupProgressListener listener,
                            CancellationToken cancellation) {
        if (zipFile == null || !Files.isRegularFile(zipFile)) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "旧版备份文件不存在");
        }
        BackupProgressListener progress = listener == null ? BackupProgressListener.NOOP : listener;
        CancellationToken cancel = cancellation == null ? CancellationToken.never() : cancellation;
        Path contents = outputDir.resolve("contents");
        try {
            Files.createDirectories(contents);
            progress.onStage(BackupStage.RESTORE_PREPARE, "导入旧版 ZIP 备份");
            int ignored = 0;
            int entries = 0;
            long total = 0;
            boolean databaseFound = false;
            boolean photoFound = false;
            boolean photoKeyFound = false;
            List<Path> photoTargets = new ArrayList<>();
            try (ZipFile zip = new ZipFile(zipFile.toFile())) {
                Enumeration<? extends ZipEntry> enumeration = zip.entries();
                while (enumeration.hasMoreElements()) {
                    cancel.throwIfCancelled();
                    ZipEntry entry = enumeration.nextElement();
                    if (entry.isDirectory()) {
                        continue;
                    }
                    entries++;
                    if (entries > MAX_ENTRIES) {
                        throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "旧版备份条目过多");
                    }
                    String name = entry.getName().replace('\\', '/');
                    if (name.contains("../") || name.startsWith("/") || name.contains(":/")) {
                        throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "旧版备份路径非法");
                    }
                    if ("fitness_analyzer.db".equals(name)) {
                        Path target = contents.resolve("database").resolve("fitness_analyzer.db");
                        total += extract(zip, entry, target, total, cancel);
                        databaseFound = true;
                    } else if (name.startsWith("photos/") && name.length() > "photos/".length()
                            && !name.endsWith("/")) {
                        Path target = BackupPaths.resolveInside(contents, "files/" + name);
                        total += extract(zip, entry, target, total, cancel);
                        photoTargets.add(target);
                        photoFound = true;
                    } else if ("vault/photo.key".equals(name)) {
                        Path target = contents.resolve("files").resolve("secrets").resolve("photo.key");
                        total += extract(zip, entry, target, total, cancel);
                        photoKeyFound = true;
                    } else {
                        ignored++;
                    }
                }
            }
            if (!databaseFound) {
                throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "旧版备份缺少数据库");
            }
            Path database = contents.resolve("database").resolve("fitness_analyzer.db");
            int schema = BackupIntegrityVerifier.userVersion(database);
            List<BackupFileEntry> fileEntries = new ArrayList<>();
            BackupSnapshotService.FileDigest dbDigest = BackupSnapshotService.digest(database);
            fileEntries.add(new BackupFileEntry("database/fitness_analyzer.db",
                    BackupFileEntry.Kind.DATABASE, dbDigest.size(), dbDigest.sha256()));
            for (Path photo : photoTargets) {
                String relative = contents.relativize(photo).toString().replace('\\', '/');
                BackupSnapshotService.FileDigest digest = BackupSnapshotService.digest(photo);
                fileEntries.add(new BackupFileEntry(relative, BackupFileEntry.Kind.PHOTO,
                        digest.size(), digest.sha256()));
            }
            if (photoKeyFound) {
                Path key = contents.resolve("files").resolve("secrets").resolve("photo.key");
                BackupSnapshotService.FileDigest digest = BackupSnapshotService.digest(key);
                fileEntries.add(new BackupFileEntry("files/secrets/photo.key",
                        BackupFileEntry.Kind.PHOTO_KEY, digest.size(), digest.sha256()));
            }
            BackupScope scope = new BackupScope(photoFound || photoKeyFound, false, false);
            Map<String, Long> counts = BackupIntegrityVerifier.readTableCounts(database);
            BackupManifest manifest = new BackupManifest(BackupManifest.FORMAT,
                    "bk-legacy-" + java.util.UUID.randomUUID(), "legacy-workspace",
                    java.time.Instant.now().toString(), schema, scope, util.AppInfo.VERSION,
                    "legacy-zip", dbDigest.size(), dbDigest.sha256(), counts, fileEntries,
                    photoKeyFound);
            Path manifestFile = contents.resolve(BackupArchiveCodec.MANIFEST_ENTRY);
            Files.writeString(manifestFile, manifest.toJsonText(), StandardCharsets.UTF_8);
            return new Result(new BackupArchiveCodec.ExtractedBackup(manifest, contents, database,
                    contents.resolve("files"), manifestFile), ignored);
        } catch (BackupException e) {
            BackupPaths.deleteRecursivelyQuietly(contents);
            throw e;
        } catch (IOException e) {
            BackupPaths.deleteRecursivelyQuietly(contents);
            throw new BackupException(BackupException.Code.IO_FAILURE, "导入旧版备份失败", e);
        }
    }

    private static long extract(ZipFile zip, ZipEntry entry, Path target, long total,
                                CancellationToken cancel) throws IOException {
        Files.createDirectories(target.getParent());
        long declared = entry.getSize();
        long compressed = entry.getCompressedSize();
        if (declared > MAX_SINGLE_FILE_BYTES) {
            throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "旧版备份单文件过大");
        }
        if (declared > 1024 * 1024 && compressed > 0 && declared / compressed > 100) {
            throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "旧版备份压缩比异常");
        }
        long written = 0;
        try (InputStream input = zip.getInputStream(entry);
             OutputStream output = Files.newOutputStream(target)) {
            byte[] buffer = new byte[BUFFER];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                cancel.throwIfCancelled();
                if (read > 0) {
                    written += read;
                    if (written > MAX_SINGLE_FILE_BYTES || total + written > MAX_TOTAL_BYTES) {
                        throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "旧版备份解压超限");
                    }
                    output.write(buffer, 0, read);
                }
            }
        }
        return written;
    }
}

