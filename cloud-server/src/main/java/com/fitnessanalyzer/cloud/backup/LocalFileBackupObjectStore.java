package com.fitnessanalyzer.cloud.backup;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 本地文件对象存储：{@code <root>/<workspaceUuid>/<backupUuid>/chunk-XXXXXX.bin}。
 *
 * <p>写入先落到同目录的 {@code .tmp-<uuid>} 再 ATOMIC_MOVE，避免读到半截文件。
 * 所有路径都由 UUID 与服务端索引拼出；任何越界或非法 key 都会被拒绝。</p>
 */
@Component
public class LocalFileBackupObjectStore implements BackupObjectStore {

    private static final Logger log = LoggerFactory.getLogger(LocalFileBackupObjectStore.class);

    private static final String CHUNK_FILE = "chunk-%06d.bin";
    private static final Pattern CHUNK_KEY = Pattern.compile(
            "^([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/"
                    + "([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/"
                    + "chunk-(\\d{6})\\.bin$");
    private static final Pattern TMP_KEY = Pattern.compile(
            "^([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/"
                    + "([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})/"
                    + "\\.tmp-[0-9a-fA-F-]{36}$");

    private final Path root;

    public LocalFileBackupObjectStore(BackupProperties properties) {
        this.root = properties.storageRoot();
        try {
            Files.createDirectories(root);
        } catch (IOException ex) {
            throw new UncheckedIOException("unable to create backup storage directory", ex);
        }
    }

    public Path root() {
        return root;
    }

    @Override
    public String put(UUID workspaceId, UUID backupId, int chunkIndex, InputStream source,
            long maxBytes) {
        Path target = resolve(workspaceId, backupId, chunkIndex);
        Path directory = target.getParent();
        Path temp = directory.resolve(".tmp-" + UUID.randomUUID());
        try {
            Files.createDirectories(directory);
            long written = copyBounded(source, temp, maxBytes);
            if (written == 0) {
                throw new BackupStorageException("backup chunk must not be empty");
            }
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ex) {
            deleteQuietly(temp);
            throw new BackupStorageException("unable to store backup chunk", ex);
        } catch (RuntimeException ex) {
            deleteQuietly(temp);
            throw ex;
        }
        return key(workspaceId, backupId, chunkIndex);
    }

    private static long copyBounded(InputStream source, Path temp, long maxBytes) throws IOException {
        long total = 0;
        byte[] buffer = new byte[16 * 1024];
        try (var output = Files.newOutputStream(temp)) {
            int read;
            while ((read = source.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new BackupStorageException("backup chunk exceeds the maximum size");
                }
                output.write(buffer, 0, read);
            }
        }
        return total;
    }

    @Override
    public InputStream open(UUID workspaceId, UUID backupId, int chunkIndex) {
        Path target = resolve(workspaceId, backupId, chunkIndex);
        try {
            return Files.newInputStream(target);
        } catch (IOException ex) {
            throw new BackupStorageException("backup chunk is not readable", ex);
        }
    }

    @Override
    public long size(UUID workspaceId, UUID backupId, int chunkIndex) {
        try {
            return Files.size(resolve(workspaceId, backupId, chunkIndex));
        } catch (IOException ex) {
            throw new BackupStorageException("backup chunk is not readable", ex);
        }
    }

    @Override
    public boolean exists(UUID workspaceId, UUID backupId, int chunkIndex) {
        return Files.isRegularFile(resolve(workspaceId, backupId, chunkIndex));
    }

    @Override
    public void delete(UUID workspaceId, UUID backupId, int chunkIndex) {
        deleteQuietly(resolve(workspaceId, backupId, chunkIndex));
    }

    @Override
    public void deleteByKey(String objectKey) {
        deleteQuietly(resolveKey(objectKey));
    }

    @Override
    public boolean existsByKey(String objectKey) {
        return Files.isRegularFile(resolveKey(objectKey));
    }

    @Override
    public List<StoredObject> listOlderThan(Instant cutoff) {
        List<StoredObject> result = new ArrayList<>();
        if (!Files.isDirectory(root)) {
            return result;
        }
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                    if (!attributes.isRegularFile() || attributes.lastModifiedTime().toInstant()
                            .isAfter(cutoff)) {
                        return FileVisitResult.CONTINUE;
                    }
                    String relative = relativeKey(file);
                    if (isObjectKey(relative) || isTempKey(relative)) {
                        result.add(new StoredObject(relative,
                                attributes.lastModifiedTime().toInstant(), attributes.size()));
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException ex) {
                    log.warn("skip unreadable backup storage entry");
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ex) {
            throw new BackupStorageException("unable to scan backup storage", ex);
        }
        return result;
    }

    @Override
    public int deleteEmptyDirectories() {
        int[] removed = {0};
        if (!Files.isDirectory(root)) {
            return 0;
        }
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult postVisitDirectory(Path directory, IOException ex)
                        throws IOException {
                    if (directory.equals(root)) {
                        return FileVisitResult.CONTINUE;
                    }
                    String relative = root.relativize(directory).toString().replace('\\', '/');
                    if (!isWorkspaceDirectory(relative) && !isBackupDirectory(relative)) {
                        return FileVisitResult.CONTINUE;
                    }
                    try (var entries = Files.list(directory)) {
                        if (entries.findAny().isEmpty()) {
                            Files.delete(directory);
                            removed[0]++;
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ex) {
            throw new BackupStorageException("unable to clean backup storage directories", ex);
        }
        return removed[0];
    }

    @Override
    public String key(UUID workspaceId, UUID backupId, int chunkIndex) {
        if (workspaceId == null || backupId == null) {
            throw new IllegalArgumentException("backup object path requires server ids");
        }
        if (chunkIndex < 0 || chunkIndex > 999_999) {
            throw new IllegalArgumentException("chunk index out of range");
        }
        return workspaceId + "/" + backupId + "/" + String.format(Locale.ROOT, CHUNK_FILE, chunkIndex);
    }

    private Path resolve(UUID workspaceId, UUID backupId, int chunkIndex) {
        String relative = key(workspaceId, backupId, chunkIndex);
        return safeResolve(relative);
    }

    private Path resolveKey(String objectKey) {
        if (objectKey == null || !(isObjectKey(objectKey) || isTempKey(objectKey))) {
            throw new IllegalArgumentException("invalid backup object key");
        }
        return safeResolve(objectKey);
    }

    private Path safeResolve(String relative) {
        Path resolved = root.resolve(relative).normalize();
        if (!resolved.startsWith(root) || resolved.equals(root)) {
            throw new IllegalArgumentException("backup object path escapes storage root");
        }
        return resolved;
    }

    private String relativeKey(Path file) {
        return root.relativize(file).toString().replace('\\', '/');
    }

    private static boolean isObjectKey(String key) {
        Matcher matcher = CHUNK_KEY.matcher(key);
        return matcher.matches() && isUuid(matcher.group(1)) && isUuid(matcher.group(2));
    }

    private static boolean isTempKey(String key) {
        Matcher matcher = TMP_KEY.matcher(key);
        return matcher.matches() && isUuid(matcher.group(1)) && isUuid(matcher.group(2));
    }

    private static boolean isWorkspaceDirectory(String relative) {
        return relative.indexOf('/') < 0 && isUuid(relative);
    }

    private static boolean isBackupDirectory(String relative) {
        String[] parts = relative.split("/");
        return parts.length == 2 && isUuid(parts[0]) && isUuid(parts[1]);
    }

    private static boolean isUuid(String value) {
        try {
            return UUID.fromString(value).toString().equalsIgnoreCase(value);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException ex) {
            log.warn("unable to delete backup object file");
        }
    }
}