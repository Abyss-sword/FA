package service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import util.StoragePaths;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProgressPhotoStoreTest {

    @TempDir
    static Path tempDir;

    @BeforeEach
    void setUp() {
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, tempDir.resolve("photo-data").toString());
        StoragePaths.resetForTesting();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
    }

    @Test
    void savesListsAndDeletesPhotos() throws Exception {
        Path source = tempDir.resolve("source.png");
        Files.write(source, new byte[]{1, 2, 3, 4});
        LocalDate date = LocalDate.of(2026, 3, 1);

        Path saved = ProgressPhotoStore.save("照片计划", date, source.toFile());
        assertTrue(Files.exists(saved), "照片应复制到数据目录");

        List<ProgressPhotoStore.PhotoEntry> photos = ProgressPhotoStore.list("照片计划");
        assertEquals(1, photos.size());
        assertEquals(date, photos.get(0).date());

        assertTrue(ProgressPhotoStore.delete("照片计划", saved));
        assertEquals(0, ProgressPhotoStore.list("照片计划").size());
    }

    @Test
    void refusesToDeleteFilesOutsidePhotoDirectory() throws Exception {
        Path outside = tempDir.resolve("outside.txt");
        Files.writeString(outside, "x");
        assertFalse(ProgressPhotoStore.delete("照片计划", outside));
        assertTrue(Files.exists(outside));
    }

    @Test
    void savingInvalidSourceThrows() {
        File missing = tempDir.resolve("missing.png").toFile();
        boolean threw = false;
        try {
            ProgressPhotoStore.save("照片计划", LocalDate.now(), missing);
        } catch (Exception e) {
            threw = true;
        }
        assertTrue(threw, "不存在的源文件应报错");
    }
}
