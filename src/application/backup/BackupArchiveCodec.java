package application.backup;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import application.backup.crypto.BackupContainerReader;
import application.backup.crypto.BackupContainerWriter;
import application.backup.crypto.BackupCryptoException;
import application.backup.crypto.BackupKeyBundle;
import application.backup.crypto.EncryptedContainer;

/**
 * 版本化备份容器编解码（3.5-A）。
 *
 * <p>内部归档是受限 ZIP（清单 + 数据库 + 文件）；外层是 FABK-1 分块加密容器。
 * 写入时先做内部 ZIP 再做容器加密；读取时先解密到暂存，再按严格限制解压，
 * 并逐条复核清单中的路径/大小/哈希。任何路径穿越、压缩炸弹、重复条目、
 * 清单与文件不一致都会被拒绝。</p>
 */
public final class BackupArchiveCodec {

    public static final String MANIFEST_ENTRY = "backup-manifest.json";
    public static final String DATABASE_ENTRY = "database/fitness_analyzer.db";
    public static final int MAX_ENTRIES = 10_000;
    public static final long MAX_SINGLE_FILE_BYTES = 2L * 1024L * 1024L * 1024L;
    public static final long MAX_TOTAL_BYTES = 80L * 1024L * 1024L * 1024L;
    public static final int MAX_COMPRESSION_RATIO = 100;
    public static final int MANIFEST_MAX_BYTES = 4 * 1024 * 1024;

    private static final int BUFFER = 64 * 1024;

    /** 写入结果。 */
    public record ArchiveResult(EncryptedContainer.ContainerInfo container, BackupManifest manifest,
                                BackupPublicManifest publicManifest) {
    }

    /** 解压结果：根目录、清单、数据库与文件目录。 */
    public record ExtractedBackup(BackupManifest manifest, Path rootDir, Path databaseFile,
                                  Path filesDir, Path manifestFile) {
    }

    /** 把快照打包为内部 ZIP 并加密为容器；调用方负责删除快照暂存与临时 zip。 */
    public ArchiveResult write(BackupSnapshotService.BackupSnapshot snapshot, Path output,
                               BackupKeyBundle bundle, BackupProgressListener listener,
                               CancellationToken cancellation) {
        if (snapshot == null || output == null || bundle == null) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "备份写入参数为空");
        }
        BackupProgressListener progress = listener == null ? BackupProgressListener.NOOP : listener;
        CancellationToken cancel = cancellation == null ? CancellationToken.never() : cancellation;
        Path archive = snapshot.stagingDir().resolve("archive.zip");
        try {
            progress.onStage(BackupStage.ARCHIVE, "生成内部归档");
            writeZip(snapshot, archive, cancel);
            progress.onStage(BackupStage.ENCRYPT, "加密备份容器");
            EncryptedContainer.ContainerInfo container = BackupContainerWriter.write(archive,
                    output, bundle, snapshot.manifest().backupId(), snapshot.manifest().workspaceId());
            long containerBytes = Files.size(output);
            int transportChunkSize = 1024 * 1024;
            int transportChunks = (int) ((containerBytes - 1) / transportChunkSize + 1);
            BackupPublicManifest publicManifest = new BackupPublicManifest(
                    BackupPublicManifest.CONTAINER_FORMAT, BackupPublicManifest.CIPHER_SUITE,
                    snapshot.manifest().schemaVersion(), bundle.keyVersion(),
                    transportChunkSize, transportChunks,
                    container.header().plaintextBytes(), containerBytes,
                    container.containerSha256(), snapshot.manifest().scope(),
                    snapshot.manifest().createdAt(), snapshot.manifest().deviceLabel());
            return new ArchiveResult(container, snapshot.manifest(), publicManifest);
        } catch (BackupCryptoException e) {
            throw new BackupException(BackupException.Code.ENCRYPTION_FAILED,
                    "加密备份容器失败", e);
        } catch (IOException e) {
            throw new BackupException(BackupException.Code.IO_FAILURE, "写入备份归档失败", e);
        } finally {
            try {
                Files.deleteIfExists(archive);
            } catch (IOException ignored) {
                // 临时文件清理失败不影响结果
            }
        }
    }

    private void writeZip(BackupSnapshotService.BackupSnapshot snapshot, Path archive,
                          CancellationToken cancel) throws IOException {
        Set<String> written = new HashSet<>();
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            zip.setLevel(6);
            addEntry(zip, MANIFEST_ENTRY, snapshot.manifestFile(), written, cancel);
            addEntry(zip, DATABASE_ENTRY, snapshot.databaseFile(), written, cancel);
            List<BackupFileEntry> files = new ArrayList<>();
            for (BackupFileEntry entry : snapshot.manifest().entries()) {
                if (entry.kind() == BackupFileEntry.Kind.DATABASE) {
                    continue;
                }
                files.add(entry);
            }
            files.sort(Comparator.comparing(BackupFileEntry::path));
            for (BackupFileEntry entry : files) {
                cancel.throwIfCancelled();
                Path source = BackupPaths.resolveInside(snapshot.filesDir(),
                        entry.path().substring("files/".length()));
                addEntry(zip, entry.path(), source, written, cancel);
            }
        }
    }

    private static void addEntry(ZipOutputStream zip, String name, Path source,
                                 Set<String> written, CancellationToken cancel) throws IOException {
        if (!written.add(name)) {
            throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "备份条目重复");
        }
        ZipEntry entry = new ZipEntry(name);
        entry.setTime(0L);
        zip.putNextEntry(entry);
        try (InputStream input = Files.newInputStream(source)) {
            byte[] buffer = new byte[BUFFER];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                cancel.throwIfCancelled();
                if (read > 0) {
                    zip.write(buffer, 0, read);
                }
            }
        }
        zip.closeEntry();
    }

    /**
     * 解密容器并解压到 outputDir。
     *
     * @return 解压结果；调用方负责清理 outputDir
     */
    public ExtractedBackup extract(Path container, BackupKeyBundle bundle, Path outputDir,
                                   BackupProgressListener listener, CancellationToken cancellation) {
        if (container == null || bundle == null || outputDir == null) {
            throw new BackupException(BackupException.Code.INVALID_ARGUMENT, "恢复读取参数为空");
        }
        BackupProgressListener progress = listener == null ? BackupProgressListener.NOOP : listener;
        CancellationToken cancel = cancellation == null ? CancellationToken.never() : cancellation;
        Path archive = outputDir.resolve("archive.zip");
        try {
            Files.createDirectories(outputDir);
            progress.onStage(BackupStage.DECRYPT, "解密备份容器");
            EncryptedContainer.ContainerHeader header = BackupContainerReader.decryptTo(container,
                    bundle, archive);
            cancel.throwIfCancelled();
            progress.onStage(BackupStage.RESTORE_PREPARE, "解压并校验备份归档");
            Path contents = outputDir.resolve("contents");
            Files.createDirectories(contents);
            extractZip(archive, contents, cancel);
            Files.deleteIfExists(archive);
            Path manifestFile = BackupPaths.resolveInside(contents, MANIFEST_ENTRY);
            if (!Files.isRegularFile(manifestFile)) {
                throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "备份清单缺失");
            }
            if (Files.size(manifestFile) > MANIFEST_MAX_BYTES) {
                throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "备份清单过大");
            }
            BackupManifest manifest = BackupManifest.fromJsonText(
                    Files.readString(manifestFile, StandardCharsets.UTF_8));
            if (!manifest.backupId().equals(header.backupId())) {
                throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "清单与容器标识不一致");
            }
            if (!manifest.workspaceId().equals(header.workspaceId())) {
                throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "清单与容器工作区不一致");
            }
            verifyEntries(contents, manifest, cancel);
            Path database = contents.resolve(DATABASE_ENTRY);
            Path filesDir = contents.resolve("files");
            return new ExtractedBackup(manifest, contents, database, filesDir, manifestFile);
        } catch (BackupCryptoException e) {
            throw new BackupException(mapCrypto(e.code()), "解密备份失败：" + e.getMessage(), e);
        } catch (IOException e) {
            throw new BackupException(BackupException.Code.IO_FAILURE, "读取备份归档失败", e);
        } catch (RuntimeException e) {
            throw e;
        } finally {
            try {
                Files.deleteIfExists(archive);
            } catch (IOException ignored) {
                // 清理失败不影响失败语义
            }
        }
    }

    private static BackupException.Code mapCrypto(BackupCryptoException.Code code) {
        return switch (code) {
            case WRONG_KEY -> BackupException.Code.WRONG_KEY;
            case CORRUPT_CONTAINER, UNSUPPORTED_VERSION -> BackupException.Code.CORRUPT_CONTAINER;
            case LIMIT_EXCEEDED -> BackupException.Code.INTEGRITY_FAILED;
            default -> BackupException.Code.CORRUPT_CONTAINER;
        };
    }

    private static void verifyEntries(Path contents, BackupManifest manifest,
                                      CancellationToken cancel) throws IOException {
        boolean databaseSeen = false;
        Set<String> expected = new HashSet<>();
        for (BackupFileEntry entry : manifest.entries()) {
            cancel.throwIfCancelled();
            if (!expected.add(entry.path())) {
                throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "清单条目重复");
            }
            Path file = BackupPaths.resolveInside(contents, entry.path());
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "备份文件缺失");
            }
            long size = Files.size(file);
            if (size != entry.sizeBytes()) {
                throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "备份文件大小不一致");
            }
            String sha256 = hashFile(file);
            if (!sha256.equals(entry.sha256())) {
                throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "备份文件哈希不一致");
            }
            if (entry.kind() == BackupFileEntry.Kind.DATABASE) {
                if (!DATABASE_ENTRY.equals(entry.path())) {
                    throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "数据库条目路径非法");
                }
                databaseSeen = true;
            }
        }
        if (!databaseSeen) {
            throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "备份缺少数据库");
        }
        // 逐条校验后确认目录内没有清单之外的文件（避免夹带/更新型注入）。
        try (var stream = Files.walk(contents)) {
            List<Path> extras = new ArrayList<>();
            stream.filter(Files::isRegularFile).forEach(file -> {
                String relative = contents.relativize(file).toString().replace('\\', '/');
                if (!MANIFEST_ENTRY.equals(relative) && !expected.contains(relative)) {
                    extras.add(file);
                }
            });
            if (!extras.isEmpty()) {
                throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "备份包含清单之外的文件");
            }
        }
    }

    private void extractZip(Path archive, Path targetRoot, CancellationToken cancel)
            throws IOException {
        Files.createDirectories(targetRoot);
        int entries = 0;
        long total = 0;
        try (ZipFile zip = new ZipFile(archive.toFile())) {
            var enumeration = zip.entries();
            while (enumeration.hasMoreElements()) {
                cancel.throwIfCancelled();
                ZipEntry entry = enumeration.nextElement();
                if (entry.isDirectory()) {
                    continue;
                }
                entries++;
                if (entries > MAX_ENTRIES) {
                    throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "备份条目过多");
                }
                String name = normalizeEntryName(entry.getName());
                Path target = BackupPaths.resolveInside(targetRoot, name);
                Files.createDirectories(target.getParent());
                long declared = entry.getSize();
                long compressed = entry.getCompressedSize();
                if (declared > MAX_SINGLE_FILE_BYTES) {
                    throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "备份单文件过大");
                }
                if (declared > 1024 * 1024 && compressed > 0
                        && declared / compressed > MAX_COMPRESSION_RATIO) {
                    throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "备份压缩比异常");
                }
                try (InputStream input = zip.getInputStream(entry);
                     OutputStream output = Files.newOutputStream(target)) {
                    byte[] buffer = new byte[BUFFER];
                    long written = 0;
                    int read;
                    while ((read = input.read(buffer)) >= 0) {
                        cancel.throwIfCancelled();
                        if (read > 0) {
                            written += read;
                            total += read;
                            if (written > MAX_SINGLE_FILE_BYTES || total > MAX_TOTAL_BYTES) {
                                throw new BackupException(BackupException.Code.INTEGRITY_FAILED,
                                        "备份解压总量超过限制");
                            }
                            output.write(buffer, 0, read);
                        }
                    }
                }
            }
        }
    }

    private static String normalizeEntryName(String raw) {
        String name = raw == null ? "" : raw.replace('\\', '/');
        if (name.isBlank() || name.startsWith("/") || name.contains("../")
                || name.startsWith("../") || name.contains(":/")) {
            throw new BackupException(BackupException.Code.INTEGRITY_FAILED, "备份条目路径非法");
        }
        return name;
    }

    private static String hashFile(Path file) throws IOException {
        try (InputStream input = Files.newInputStream(file)) {
            MessageDigest digest = BackupSnapshotService.sha256();
            byte[] buffer = new byte[BUFFER];
            int read;
            while ((read = input.read(buffer)) >= 0) {
                if (read > 0) digest.update(buffer, 0, read);
            }
            return BackupSnapshotService.hex(digest.digest());
        }
    }
}

