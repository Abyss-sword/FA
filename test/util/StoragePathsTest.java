package util;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 数据目录解析、备份与旧数据迁移。 */
class StoragePathsTest {

    @TempDir
    Path tempDir;

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
    }

    private Path useDataDir(String name) {
        Path dir = tempDir.resolve(name);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, dir.toString());
        StoragePaths.resetForTesting();
        return dir;
    }

    @Test
    void explicitDataDirIsCreatedAndUsed() {
        Path dir = useDataDir("fa-data");

        assertEquals(dir.toAbsolutePath().normalize(), StoragePaths.dataDir());
        assertTrue(Files.isDirectory(dir));
        assertEquals(dir.resolve("fitness_analyzer.db"), StoragePaths.dbPath());
        assertEquals(dir.resolve("backup"), StoragePaths.backupDir());
        assertTrue(StoragePaths.dbUrl().startsWith("jdbc:sqlite:"));
        assertTrue(StoragePaths.dbUrl().contains("fitness_analyzer.db"));
    }

    @Test
    void initializeIsIdempotent() {
        useDataDir("fa-idempotent");

        assertSame(StoragePaths.dataDir(), StoragePaths.dataDir());
    }

    @Test
    void backupsAreCreatedAndPrunedToSeven() throws IOException {
        Path dir = tempDir.resolve("fa-backup");
        Files.createDirectories(dir.resolve("backup"));
        Files.write(dir.resolve("fitness_analyzer.db"), new byte[] {1, 2, 3});
        for (int i = 0; i < 9; i++) {
            Path old = dir.resolve("backup").resolve("fitness_analyzer-2020010" + (i % 9) + "-00000" + i + ".db");
            Files.write(old, new byte[] {(byte) i});
            old.toFile().setLastModified(1_000_000L + i);
        }
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, dir.toString());
        StoragePaths.resetForTesting();

        StoragePaths.dataDir();

        try (var stream = Files.list(dir.resolve("backup"))) {
            List<Path> backups = stream.toList();
            assertEquals(7, backups.size(), "备份应保留 7 份");
        }
    }

    @Test
    void legacyFilesAreCopiedAndMarked() throws IOException {
        Path source = Files.createDirectories(tempDir.resolve("legacy"));
        byte[] content = "legacy-db".getBytes();
        Files.write(source.resolve("fitness_analyzer.db"), content);
        useDataDir("fa-migrate");
        StoragePaths.dataDir();

        StoragePaths.migrateLegacyFiles(source);

        Path migrated = StoragePaths.dbPath();
        assertTrue(Files.isRegularFile(migrated));
        assertArrayEquals(content, Files.readAllBytes(migrated));
        assertFalse(Files.exists(source.resolve("fitness_analyzer.db")), "旧文件应改名为 .migrated");
        assertTrue(Files.isRegularFile(source.resolve("fitness_analyzer.db.migrated")));
    }

    @Test
    void migrationKeepsExistingTargetAndDoesNotTouchSource() throws IOException {
        Path source = Files.createDirectories(tempDir.resolve("legacy2"));
        Files.write(source.resolve("fitness_analyzer.db"), "newer".getBytes());
        Path dir = useDataDir("fa-existing");
        Files.createDirectories(dir);
        Files.write(dir.resolve("fitness_analyzer.db"), "current".getBytes());
        StoragePaths.dataDir();

        StoragePaths.migrateLegacyFiles(source);

        assertArrayEquals("current".getBytes(), Files.readAllBytes(dir.resolve("fitness_analyzer.db")));
        assertTrue(Files.isRegularFile(source.resolve("fitness_analyzer.db")), "已有目标时不应动旧文件");
    }
}
