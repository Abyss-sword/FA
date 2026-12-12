package storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Comparator;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import util.StoragePaths;

/**
 * 启动自动备份的 WAL 一致性（M1-03 / Gap D4）。
 *
 * <p>数据库处于 WAL 模式时，已提交但未 checkpoint 的数据只在 {@code -wal} 文件里。
 * {@link StoragePaths#backupDatabase()} 必须先 {@code PRAGMA wal_checkpoint(TRUNCATE)} 再复制主库；
 * 复制出来的备份必须能读到刚提交的行。
 */
class StoragePathsBackupWalTest {

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, tempDir.resolve("data").toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    @Test
    @DisplayName("WAL 未 checkpoint 时备份：副本包含刚提交的数据")
    void backupContainsRowsStillInWal() throws Exception {
        Database.initialize();

        // 保持写连接不关闭，避免 SQLite 在最后一个连接关闭时自动 checkpoint。
        try (Connection writer = Database.getConnection()) {
            try (Statement stmt = writer.createStatement()) {
                stmt.executeUpdate("INSERT INTO training_plan (name) VALUES ('WAL 备份验证')");
            }
            Path db = StoragePaths.dbPath();
            Path wal = Path.of(db.toString() + "-wal");
            assertTrue(Files.exists(wal), "前置条件：WAL 模式应产生 -wal 文件");
            assertTrue(Files.size(wal) > 0, "前置条件：刚提交的数据应还在 WAL 中");

            // 重新触发数据目录初始化 == 应用启动自动备份
            StoragePaths.resetForTesting();
            StoragePaths.dataDir();

            Path backup = latestBackup();
            assertNotNull(backup, "应生成启动自动备份");
            try (Connection backupConn = DriverManager.getConnection(jdbcUrl(backup));
                 Statement stmt = backupConn.createStatement();
                 ResultSet rs = stmt.executeQuery(
                         "SELECT COUNT(*) FROM training_plan WHERE name = 'WAL 备份验证'")) {
                assertTrue(rs.next());
                assertEquals(1, rs.getInt(1),
                        "备份副本必须包含 checkpoint 前仍在 WAL 中的已提交数据");
            }
        }
    }

    @Test
    @DisplayName("checkpoint 失败（非 SQLite 文件）时跳过备份，不复制可疑数据")
    void invalidDatabaseFileSkipsBackup() throws Exception {
        Path dataDir = tempDir.resolve("data");
        Files.createDirectories(dataDir);
        // 首次初始化：目录里还没有数据库，不产生备份
        StoragePaths.dataDir();
        assertEquals(0, countBackups(), "没有数据库时不应产生备份");

        // 放一个非 SQLite 文件伪装数据库：checkpoint 必然失败
        Path db = dataDir.resolve("fitness_analyzer.db");
        Files.write(db, new byte[] {1, 2, 3});
        StoragePaths.resetForTesting();
        StoragePaths.dataDir();

        assertEquals(0, countBackups(), "checkpoint 失败时不能复制无法确认完整的数据库文件");
    }

    private static Path latestBackup() throws Exception {
        Path dir = StoragePaths.backupDir();
        if (!Files.isDirectory(dir)) {
            return null;
        }
        try (Stream<Path> stream = Files.list(dir)) {
            return stream.filter(path -> path.getFileName().toString().endsWith(".db"))
                    .max(Comparator.comparing(path -> path.getFileName().toString()))
                    .orElse(null);
        }
    }

    private static long countBackups() throws Exception {
        Path dir = StoragePaths.backupDir();
        if (!Files.isDirectory(dir)) {
            return 0L;
        }
        try (Stream<Path> stream = Files.list(dir)) {
            return stream.filter(path -> path.getFileName().toString().endsWith(".db")).count();
        }
    }

    private static String jdbcUrl(Path file) {
        return "jdbc:sqlite:" + file.toAbsolutePath().toString().replace('\\', '/');
    }
}
