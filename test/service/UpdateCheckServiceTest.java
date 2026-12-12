package service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import util.AppInfo;
import util.StoragePaths;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UpdateCheckServiceTest {

    @TempDir
    static Path tempDir;

    @BeforeEach
    void setUp() {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY,
                tempDir.resolve("update-data-" + java.util.UUID.randomUUID()).toString());
        StoragePaths.resetForTesting();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
    }

    @Test
    void reportsNoUpdateWhenManifestMissing() {
        UpdateCheckService.UpdateInfo info = UpdateCheckService.checkLocalUpdate();
        assertFalse(info.available());
    }

    @Test
    void reportsAvailableForNewerVersion() {
        String newer = AppInfo.VERSION + ".1";
        UpdateCheckService.writeManifest(newer, "- 新增功能");
        UpdateCheckService.UpdateInfo info = UpdateCheckService.checkLocalUpdate();
        assertTrue(info.available());
        assertEquals(newer, info.latestVersion());
        assertTrue(info.notes().contains("新增功能"));
    }

    @Test
    void versionComparisonHandlesSegments() {
        assertEquals(1, UpdateCheckService.compareVersions("2.1", "2.0"));
        assertTrue(UpdateCheckService.compareVersions("2.0.1", "2.0") > 0);
        assertEquals(0, UpdateCheckService.compareVersions("2.0", "2.0.0"));
        assertTrue(UpdateCheckService.compareVersions("1.9", "2.0") < 0);
    }
}
