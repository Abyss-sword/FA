package storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.migration.MigrationRunner;

/** M2 修复：迁移前备份轮换策略（成功迁移后保留最新 N 份，演练/失败备份不动）。 */
class MigrationBackupRetentionTest {

    @TempDir
    Path tempDir;

    private Path write(String name) throws IOException {
        Path file = tempDir.resolve(name);
        Files.writeString(file, "backup-" + name);
        return file;
    }

    private Set<String> names() throws IOException {
        Set<String> result = new TreeSet<>();
        try (Stream<Path> stream = Files.list(tempDir)) {
            stream.filter(Files::isRegularFile)
                    .forEach(path -> result.add(path.getFileName().toString()));
        }
        return result;
    }

    @Test
    @DisplayName("保留最新 N 份 pre-v*.db，其他文件不动")
    void keepsNewestBackupsOnly() throws IOException {
        for (int i = 1; i <= 6; i++) {
            write("pre-v8-2026112" + i + "-000000-000.db");
        }
        write("pre-v8-20261129-000000-000-rehearsal.db");
        write("other.db");
        write("notes.txt");

        MigrationRunner.pruneOldBackups(tempDir, 3);

        Set<String> remaining = names();
        assertTrue(remaining.contains("pre-v8-20261124-000000-000.db"));
        assertTrue(remaining.contains("pre-v8-20261125-000000-000.db"));
        assertTrue(remaining.contains("pre-v8-20261126-000000-000.db"));
        assertEquals(3, remaining.stream().filter(name -> name.startsWith("pre-v"))
                .filter(name -> name.endsWith(".db") && !name.contains("-rehearsal")).count());
        assertTrue(remaining.contains("pre-v8-20261129-000000-000-rehearsal.db"), "演练文件不轮换");
        assertTrue(remaining.contains("other.db"));
        assertTrue(remaining.contains("notes.txt"));
    }

    @Test
    @DisplayName("keep<=0 时至少保留 1 份；目录不存在时安全返回")
    void handlesEdgeCases() throws IOException {
        write("pre-v8-a.db");
        write("pre-v8-b.db");
        MigrationRunner.pruneOldBackups(tempDir, 0);
        assertEquals(1, names().stream().filter(name -> name.startsWith("pre-v"))
                .filter(name -> name.endsWith(".db")).count());

        MigrationRunner.pruneOldBackups(tempDir.resolve("missing"), 3);
    }
}