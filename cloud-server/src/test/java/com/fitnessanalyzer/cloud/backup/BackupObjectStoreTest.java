package com.fitnessanalyzer.cloud.backup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** 本地对象存储：路径约束、原子写入、孤儿扫描与空目录清理（不依赖数据库）。 */
class BackupObjectStoreTest {

    private static final byte[] CONTENT = "ciphertext-chunk-content".getBytes(StandardCharsets.UTF_8);

    @TempDir
    Path tempDir;

    @Test
    void writesReadsAndDeletesChunkWithServerGeneratedKey() throws IOException {
        BackupObjectStore store = store();
        UUID workspaceId = UUID.randomUUID();
        UUID backupId = UUID.randomUUID();

        String key = store.put(workspaceId, backupId, 0, new ByteArrayInputStream(CONTENT),
                CONTENT.length + 1L);

        assertThat(key).isEqualTo(workspaceId + "/" + backupId + "/chunk-000000.bin");
        assertThat(store.exists(workspaceId, backupId, 0)).isTrue();
        assertThat(store.size(workspaceId, backupId, 0)).isEqualTo(CONTENT.length);
        assertThat(store.open(workspaceId, backupId, 0).readAllBytes()).isEqualTo(CONTENT);
        Path stored = tempDir.resolve(workspaceId.toString()).resolve(backupId.toString())
                .resolve("chunk-000000.bin");
        assertThat(stored).exists();
        try (var entries = Files.list(stored.getParent())) {
            assertThat(entries.map(path -> path.getFileName().toString()).toList())
                    .containsExactly("chunk-000000.bin");
        }

        store.delete(workspaceId, backupId, 0);
        assertThat(store.exists(workspaceId, backupId, 0)).isFalse();
    }

    @Test
    void rejectsOversizedChunkWithoutLeavingPartialFile() throws IOException {
        BackupObjectStore store = store();
        UUID workspaceId = UUID.randomUUID();
        UUID backupId = UUID.randomUUID();

        assertThatThrownBy(() -> store.put(workspaceId, backupId, 0,
                new ByteArrayInputStream(CONTENT), CONTENT.length - 1L))
                .isInstanceOf(BackupStorageException.class);
        assertThat(store.exists(workspaceId, backupId, 0)).isFalse();
        Path directory = tempDir.resolve(workspaceId.toString()).resolve(backupId.toString());
        try (var entries = Files.list(directory)) {
            assertThat(entries.toList()).isEmpty();
        }
    }

    @Test
    void rejectsClientSuppliedTraversalKeys() {
        BackupObjectStore store = store();
        assertThatThrownBy(() -> store.deleteByKey("../evil"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.deleteByKey("not-a-uuid/not-a-uuid/chunk-000000.bin"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.deleteByKey(UUID.randomUUID() + "/"
                + UUID.randomUUID() + "/../../etc/passwd"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.key(null, UUID.randomUUID(), 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.key(UUID.randomUUID(), UUID.randomUUID(), -1))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void listsOnlyOldUuidScopedObjectsAndRemovesEmptyDirectories() throws IOException {
        BackupObjectStore store = store();
        UUID workspaceId = UUID.randomUUID();
        UUID backupId = UUID.randomUUID();
        store.put(workspaceId, backupId, 0, new ByteArrayInputStream(CONTENT), 1024);
        store.put(workspaceId, backupId, 1, new ByteArrayInputStream(CONTENT), 1024);
        Files.setLastModifiedTime(
                tempDir.resolve(workspaceId.toString()).resolve(backupId.toString())
                        .resolve("chunk-000000.bin"),
                FileTime.from(Instant.now().minus(48, ChronoUnit.HOURS)));
        Path invalid = tempDir.resolve("not-a-uuid").resolve("whatever");
        Files.createDirectories(invalid);
        Files.writeString(invalid.resolve("chunk-000000.bin"), "x");

        List<BackupObjectStore.StoredObject> old = store.listOlderThan(
                Instant.now().minus(24, ChronoUnit.HOURS));
        assertThat(old).extracting(BackupObjectStore.StoredObject::key)
                .containsExactly(workspaceId + "/" + backupId + "/chunk-000000.bin");

        store.delete(workspaceId, backupId, 0);
        store.delete(workspaceId, backupId, 1);
        assertThat(store.deleteEmptyDirectories()).isGreaterThanOrEqualTo(2);
        assertThat(tempDir.resolve(workspaceId.toString())).doesNotExist();
        assertThat(invalid).exists();
    }

    private BackupObjectStore store() {
        BackupProperties properties = new BackupProperties();
        properties.setStorageDir(tempDir.toString());
        return new LocalFileBackupObjectStore(properties);
    }
}
