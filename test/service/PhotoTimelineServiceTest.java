package service;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

import javax.imageio.ImageIO;

import model.ProgressPhoto;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.Database;
import storage.ProgressPhotoStorage;
import util.StoragePaths;

/**
 * 照片时间轴全链路回归（M3 PH-01）：真实临时 SQLite + 真实临时文件，覆盖
 * add/list/filter/compare/delete、磁盘无明文、删除清干净、重复 uuid 拒绝、缺失文件明确报错、
 * 临时文件清理、legacy 导入与旧 ProgressPhotoStore 不回归。
 */
class PhotoTimelineServiceTest {

    private static final byte[] JPEG_MAGIC = new byte[] {
            (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0};
    private static final String PLAINTEXT_MARKER = "PLAINTEXT-PHOTO-MARKER-7c1e";

    @TempDir
    static Path tempDir;

    private static Path dataDir;
    private static Path inbox;
    private static ProgressPhotoStorage storage;

    @BeforeAll
    static void setUpAll() throws Exception {
        dataDir = tempDir.resolve("data");
        inbox = tempDir.resolve("inbox");
        Files.createDirectories(dataDir);
        Files.createDirectories(inbox);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, dataDir.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        PhotoVaultKeyStore.resetForTesting();
        Database.initialize();
        storage = new ProgressPhotoStorage();
    }

    @AfterAll
    static void tearDownAll() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        PhotoVaultKeyStore.resetForTesting();
    }

    @BeforeEach
    void cleanState() throws Exception {
        try (var connection = Database.getConnection();
             var statement = connection.createStatement()) {
            statement.execute("DELETE FROM progress_photo");
        }
        // 清掉 photos/ 下所有遗留（含 vault 与旧 legacy 明文目录），保证隐私断言互不影响。
        deleteTree(dataDir.resolve("photos"));
        Files.createDirectories(PhotoVault.vaultDir());
    }

    @Test
    @DisplayName("新增照片：加密入库、索引元数据正确、可解密读取、磁盘无明文")
    void addPhotoEncryptsIndexesAndLoads() throws Exception {
        Path source = jpegSource("inbox-1.jpg", 640, 480);
        byte[] plain = Files.readAllBytes(source);
        ProgressPhoto.Condition condition = new ProgressPhoto.Condition(
                "自然光", "正前方", "2m", "晨测");

        ProgressPhoto photo = PhotoTimelineService.addPhoto(LocalDate.of(2026, 3, 1),
                ProgressPhoto.View.FRONT, condition, source, "第一张");

        assertTrue(photo.id() > 0, "应写入自增主键");
        assertEquals(36, photo.uuid().length(), "uuid 应为标准 36 位");
        assertEquals(LocalDate.of(2026, 3, 1), photo.date());
        assertEquals(ProgressPhoto.View.FRONT, photo.view());
        assertEquals(condition, photo.condition());
        assertEquals("第一张", photo.note());
        assertEquals(640, photo.width());
        assertEquals(480, photo.height());
        assertEquals(PhotoVault.sha256(plain), photo.sha256());
        assertNotNull(photo.createdAt());
        assertTrue(photo.encryptedPath().startsWith("photos/vault/"),
                "只保存加密库内相对路径：" + photo.encryptedPath());
        assertFalse(photo.encryptedPath().contains(inbox.toString()),
                "不得保留外部源文件路径");

        Path encrypted = PhotoVault.resolveStoredPath(photo.encryptedPath());
        Path thumbnail = PhotoVault.resolveStoredPath(photo.thumbPath());
        assertTrue(Files.isRegularFile(encrypted), "原图密文存在");
        assertTrue(Files.isRegularFile(thumbnail), "缩略图密文存在");

        byte[] decrypted = PhotoTimelineService.loadImageBytes(photo.uuid());
        assertArrayEquals(plain, decrypted, "解密应还原原图字节");
        byte[] thumbBytes = PhotoTimelineService.loadThumbnailBytes(photo.uuid());
        BufferedImage thumbImage = PhotoVault.decodeImage(thumbBytes);
        assertTrue(Math.max(thumbImage.getWidth(), thumbImage.getHeight())
                <= PhotoVault.THUMBNAIL_MAX_SIDE, "缩略图最大边不应超过 320");

        // 隐私：密文无 JPEG magic、无明文标记；数据目录内任何文件都不含明文标记。
        byte[] ciphertext = Files.readAllBytes(encrypted);
        assertFalse(contains(ciphertext, JPEG_MAGIC), "密文不应含 JPEG magic");
        assertFalse(latin1(ciphertext).contains(PLAINTEXT_MARKER), "密文不应含明文标记");
        assertFalse(dataDirContains(PLAINTEXT_MARKER), "数据目录不应出现照片明文");

        List<ProgressPhoto> listed = PhotoTimelineService.list(
                LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 1), ProgressPhoto.View.FRONT);
        assertEquals(1, listed.size());
        assertEquals(photo.uuid(), listed.get(0).uuid());
        assertEquals(condition, listed.get(0).condition());
    }

    @Test
    @DisplayName("时间轴筛选：日期区间与视角过滤、日期倒序")
    void listsFilterByDateRangeAndView() throws Exception {
        insertPhoto(LocalDate.of(2026, 1, 5), ProgressPhoto.View.FRONT, "inbox-a.jpg");
        insertPhoto(LocalDate.of(2026, 2, 10), ProgressPhoto.View.SIDE, "inbox-b.jpg");
        insertPhoto(LocalDate.of(2026, 3, 20), ProgressPhoto.View.FRONT, "inbox-c.jpg");

        List<ProgressPhoto> all = PhotoTimelineService.listAll();
        assertEquals(3, all.size());
        assertEquals(LocalDate.of(2026, 3, 20), all.get(0).date(), "应按日期倒序");

        assertEquals(2, PhotoTimelineService.list(LocalDate.of(2026, 2, 1),
                LocalDate.of(2026, 3, 31)).size());
        List<ProgressPhoto> side = PhotoTimelineService.list(null, null, ProgressPhoto.View.SIDE);
        assertEquals(1, side.size());
        assertEquals(LocalDate.of(2026, 2, 10), side.get(0).date());
    }

    @Test
    @DisplayName("对比：返回两图与日期/视角/条件摘要，不生成新文件")
    void compareReturnsImagesAndSummaryWithoutNewFiles() throws Exception {
        Path firstSource = jpegSource("compare-a.jpg", 320, 240);
        Path secondSource = jpegSource("compare-b.jpg", 320, 240);
        ProgressPhoto first = PhotoTimelineService.addPhoto(LocalDate.of(2026, 1, 1),
                ProgressPhoto.View.FRONT, new ProgressPhoto.Condition("自然光", null, null, null),
                firstSource, null);
        ProgressPhoto second = PhotoTimelineService.addPhoto(LocalDate.of(2026, 2, 1),
                ProgressPhoto.View.SIDE, new ProgressPhoto.Condition(null, "侧面", "2m", null),
                secondSource, null);
        Set<String> vaultBefore = vaultFileNames();

        PhotoTimelineService.PhotoComparison comparison = PhotoTimelineService.compare(
                first.uuid(), second.uuid());
        assertArrayEquals(Files.readAllBytes(firstSource), comparison.firstImage());
        assertArrayEquals(Files.readAllBytes(secondSource), comparison.secondImage());
        String summary = comparison.summary();
        assertTrue(summary.contains("2026-01-01"), "摘要应含日期：" + summary);
        assertTrue(summary.contains("正面"), "摘要应含视角：" + summary);
        assertTrue(summary.contains("自然光"), "摘要应含拍摄条件：" + summary);
        assertEquals(vaultBefore, vaultFileNames(), "对比不应生成新的加密文件");

        assertThrows(PhotoTimelineService.PhotoException.class,
                () -> PhotoTimelineService.compare(first.uuid(), first.uuid()));
        assertThrows(PhotoTimelineService.PhotoException.class,
                () -> PhotoTimelineService.compare(first.uuid(), "missing-uuid"));
    }

    @Test
    @DisplayName("删除：加密文件与缩略图消失、索引行移除、返回备份保留说明、重复删除报错")
    void deleteRemovesFilesAndIndexAndReturnsBackupNote() throws Exception {
        ProgressPhoto photo = insertPhoto(LocalDate.of(2026, 4, 1),
                ProgressPhoto.View.BACK, "delete-me.jpg");
        Path encrypted = PhotoVault.resolveStoredPath(photo.encryptedPath());
        Path thumbnail = PhotoVault.resolveStoredPath(photo.thumbPath());
        assertTrue(Files.exists(encrypted));
        assertTrue(Files.exists(thumbnail));

        String note = PhotoTimelineService.delete(photo.uuid());
        assertEquals(PhotoTimelineService.BACKUP_RETENTION_NOTE, note);
        assertTrue(note.contains("备份 zip"), "必须说明备份保留情况：" + note);
        assertFalse(Files.exists(encrypted), "原图密文应被删除");
        assertFalse(Files.exists(thumbnail), "缩略图密文应被删除");
        assertTrue(storage.findByUuid(photo.uuid()).isEmpty(), "索引行应被移除");
        assertTrue(PhotoTimelineService.listAll().isEmpty());
        assertFalse(vaultFileNames().stream().anyMatch(name -> name.contains(photo.uuid())),
                "vault 内不应残留该照片派生文件");

        assertThrows(PhotoTimelineService.PhotoException.class,
                () -> PhotoTimelineService.delete(photo.uuid()));
    }

    @Test
    @DisplayName("缺失/被篡改的密文：读取与对比给明确错误，不静默返回空图")
    void missingOrTamperedFilesFailClearly() throws Exception {
        ProgressPhoto photo = insertPhoto(LocalDate.of(2026, 5, 1),
                ProgressPhoto.View.FRONT, "missing-file.jpg");
        Path encrypted = PhotoVault.resolveStoredPath(photo.encryptedPath());
        Files.delete(encrypted);

        PhotoVault.VaultException missing = assertThrows(PhotoVault.VaultException.class,
                () -> PhotoTimelineService.loadImageBytes(photo.uuid()));
        assertTrue(missing.getMessage().contains("缺失"),
                "缺失密文应明确报错：" + missing.getMessage());

        // 篡改密文：认证失败应明确抛出，而不是返回损坏图片。
        ProgressPhoto other = insertPhoto(LocalDate.of(2026, 5, 2),
                ProgressPhoto.View.SIDE, "tampered.jpg");
        Path tampered = PhotoVault.resolveStoredPath(other.encryptedPath());
        byte[] bytes = Files.readAllBytes(tampered);
        bytes[bytes.length - 1] = (byte) (bytes[bytes.length - 1] ^ 0x01);
        Files.write(tampered, bytes);
        assertThrows(PhotoVault.VaultException.class,
                () -> PhotoTimelineService.loadImageBytes(other.uuid()));
    }

    @Test
    @DisplayName("已删除照片不可读取；不存在的照片给明确错误")
    void deletedOrMissingPhotoRejected() throws Exception {
        ProgressPhoto photo = insertPhoto(LocalDate.of(2026, 6, 1),
                ProgressPhoto.View.OTHER, "soft-deleted.jpg");
        assertEquals(1, storage.softDelete(photo.uuid(), Instant.now()));

        PhotoTimelineService.PhotoException failure = assertThrows(
                PhotoTimelineService.PhotoException.class,
                () -> PhotoTimelineService.loadImageBytes(photo.uuid()));
        assertTrue(failure.getMessage().contains("已删除"), failure.getMessage());
        assertTrue(PhotoTimelineService.listAll().isEmpty(), "软删除照片不出现在时间轴");

        assertThrows(PhotoTimelineService.PhotoException.class,
                () -> PhotoTimelineService.loadImageBytes("no-such-uuid"));
        assertThrows(PhotoTimelineService.PhotoException.class,
                () -> PhotoTimelineService.addPhoto(LocalDate.now(), ProgressPhoto.View.FRONT,
                        null, tempDir.resolve("no-such-source.jpg"), null));
    }

    @Test
    @DisplayName("登记失败清理：重复 uuid 写入失败后不残留加密文件")
    void failedInsertCleansWrittenFiles() throws Exception {
        String uuid = UUID.randomUUID().toString();
        storage.insert(dummyRecord(uuid));
        Path source = jpegSource("duplicate-uuid.jpg", 120, 120);

        assertThrows(RuntimeException.class, () -> PhotoTimelineService.addPhoto(uuid,
                LocalDate.of(2026, 7, 1), ProgressPhoto.View.FRONT, null, source, null));
        assertFalse(Files.exists(PhotoVault.newPhotoPath(uuid)), "失败后不应残留原图密文");
        assertFalse(Files.exists(PhotoVault.newThumbnailPath(uuid)), "失败后不应残留缩略图密文");
        assertEquals(1, storage.listAll().size(), "原有索引行应保留");
    }

    @Test
    @DisplayName("临时文件清理：只删过期 .tmp- 分片，不动密文与新鲜分片")
    void purgeTempFilesOnlyRemovesStaleStagingFiles() throws Exception {
        Files.createDirectories(PhotoVault.vaultDir());
        Path stale = PhotoVault.vaultDir().resolve(".tmp-stale");
        Path fresh = PhotoVault.vaultDir().resolve(".tmp-fresh");
        Path keep = PhotoVault.vaultDir().resolve("keep.fapv");
        Files.write(stale, new byte[] {1});
        Files.write(fresh, new byte[] {2});
        Files.write(keep, new byte[] {3});
        Files.setLastModifiedTime(stale, FileTime.fromMillis(
                System.currentTimeMillis() - Duration.ofHours(2).toMillis()));

        assertEquals(1, PhotoTimelineService.purgeTempFiles(Duration.ofMinutes(10)));
        assertFalse(Files.exists(stale), "过期临时分片应被清理");
        assertTrue(Files.exists(fresh), "新鲜临时分片应保留");
        assertTrue(Files.exists(keep), "非临时文件绝不能被清理");
        assertEquals(0, PhotoTimelineService.purgeExpiredCache());
        assertThrows(PhotoTimelineService.PhotoException.class,
                () -> PhotoTimelineService.purgeTempFiles(Duration.ofMinutes(-1)));
    }

    @Test
    @DisplayName("旧照片导入：复制进加密库、标注 legacy、不删除旧明文、旧 ProgressPhotoStore 仍可用")
    void importsLegacyPhotosWithoutDeletingPlaintext() throws Exception {
        Path source = jpegSource("legacy-one.jpg", 200, 150);
        LocalDate date = LocalDate.of(2026, 8, 8);
        Path legacySaved = ProgressPhotoStore.save("旧计划", date, source.toFile());
        assertTrue(Files.isRegularFile(legacySaved), "旧逻辑应先保存明文照片");

        List<ProgressPhoto> imported = PhotoTimelineService.importLegacyPhotos("旧计划");
        assertEquals(1, imported.size());
        ProgressPhoto photo = imported.get(0);
        assertEquals(date, photo.date());
        assertTrue(photo.note().contains("legacy"), "导入记录应标注 legacy 来源：" + photo.note());
        assertArrayEquals(Files.readAllBytes(source),
                PhotoTimelineService.loadImageBytes(photo.uuid()));
        assertTrue(Files.isRegularFile(legacySaved), "导入不得删除旧明文文件，交由用户确认");
        assertEquals(1, ProgressPhotoStore.list("旧计划").size(), "旧 ProgressPhotoStore 仍应可用");

        Path encrypted = PhotoVault.resolveStoredPath(photo.encryptedPath());
        assertFalse(latin1(Files.readAllBytes(encrypted)).contains(PLAINTEXT_MARKER),
                "导入后的 vault 文件应为密文");
    }

    @Test
    @DisplayName("默认禁止外发：EXTERNAL_UPLOAD_DISABLED 恒为 true，未删除/未登记照片不返回数据")
    void externalUploadIsDisabledByDefault() {
        assertTrue(PhotoTimelineService.EXTERNAL_UPLOAD_DISABLED,
                "照片库默认必须禁止外发（本包不引入网络能力）");
        assertThrows(PhotoTimelineService.PhotoException.class,
                () -> PhotoTimelineService.loadThumbnailBytes("no-such-uuid"));
    }

    // ---- 测试数据与辅助 ----

    private static ProgressPhoto insertPhoto(LocalDate date, ProgressPhoto.View view, String name)
            throws Exception {
        Path source = jpegSource(name, 320, 240);
        return PhotoTimelineService.addPhoto(date, view,
                new ProgressPhoto.Condition("自然光", "正前方", "2m", null), source, "测试照片");
    }

    private static ProgressPhoto dummyRecord(String uuid) {
        return new ProgressPhoto(0, uuid, LocalDate.of(2026, 1, 1), ProgressPhoto.View.FRONT,
                null, "photos/vault/other-" + uuid + ".fapv", null, null, null, null, null,
                Instant.now(), null);
    }

    private static Path jpegSource(String name, int width, int height) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        try {
            graphics.setColor(new Color(30, 90, 160));
            graphics.fillRect(0, 0, width, height);
            graphics.setColor(Color.WHITE);
            graphics.drawString(PLAINTEXT_MARKER, 4, Math.max(10, height / 2));
        } finally {
            graphics.dispose();
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "jpg", output), "测试环境应能写出 JPEG");
        byte[] marker = ("\n" + PLAINTEXT_MARKER).getBytes(StandardCharsets.US_ASCII);
        byte[] jpeg = output.toByteArray();
        byte[] result = java.util.Arrays.copyOf(jpeg, jpeg.length + marker.length);
        System.arraycopy(marker, 0, result, jpeg.length, marker.length);
        Path file = inbox.resolve(name);
        Files.write(file, result);
        return file;
    }

    private static Set<String> vaultFileNames() throws Exception {
        Path vault = PhotoVault.vaultDir();
        if (!Files.isDirectory(vault)) {
            return Set.of();
        }
        try (Stream<Path> stream = Files.list(vault)) {
            return stream.map(path -> path.getFileName().toString())
                    .collect(java.util.stream.Collectors.toSet());
        }
    }

    /** 递归检查数据目录内是否有文件包含指定明文标记（隐私证据）。 */
    private static boolean dataDirContains(String marker) throws Exception {
        byte[] needle = marker.getBytes(StandardCharsets.US_ASCII);
        List<Path> files = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(dataDir)) {
            stream.filter(Files::isRegularFile).forEach(files::add);
        }
        for (Path file : files) {
            if (contains(Files.readAllBytes(file), needle)) {
                return true;
            }
        }
        return false;
    }

    private static void deleteTree(Path root) throws Exception {
        if (!Files.exists(root)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(root)) {
            for (Path path : stream.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static String latin1(byte[] data) {
        return new String(data, StandardCharsets.ISO_8859_1);
    }

    private static boolean contains(byte[] haystack, byte[] needle) {
        if (needle.length == 0 || haystack.length < needle.length) {
            return false;
        }
        outer:
        for (int i = 0; i <= haystack.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }
}
