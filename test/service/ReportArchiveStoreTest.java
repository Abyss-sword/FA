package service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import util.StoragePaths;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReportArchiveStoreTest {

    @TempDir
    static Path tempDir;

    @BeforeEach
    void setUp() {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, tempDir.resolve("report-data").toString());
        StoragePaths.resetForTesting();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
    }

    @Test
    void savesListsLoadsAndDeletesReports() throws Exception {
        ReportArchiveStore.ArchivedReport saved = ReportArchiveStore.save(
                "存档计划", "训练分析报告", "# 报告\n内容");
        assertTrue(saved.fileName().endsWith(".md"));

        List<ReportArchiveStore.ArchivedReport> reports = ReportArchiveStore.list("存档计划");
        assertEquals(1, reports.size());
        assertEquals("训练分析报告", reports.get(0).title());
        assertEquals("# 报告\n内容", ReportArchiveStore.load(reports.get(0).path()));

        assertTrue(ReportArchiveStore.delete(reports.get(0).path()));
        assertTrue(ReportArchiveStore.list("存档计划").isEmpty());
    }

    @Test
    void listReturnsEmptyWhenNoDirectory() {
        assertTrue(ReportArchiveStore.list("不存在的计划").isEmpty());
        assertFalse(ReportArchiveStore.delete(tempDir.resolve("missing.md")));
    }
}
