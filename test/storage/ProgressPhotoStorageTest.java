package storage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import model.ProgressPhoto;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import util.StoragePaths;

/**
 * {@link ProgressPhotoStorage} 真实临时 SQLite 回归：插入/按 uuid 查询/时间轴筛选/
 * 软删除/物理清理/重复 uuid 拒绝/条件 JSON 往返/空值不伪造。
 */
class ProgressPhotoStorageTest {

    @TempDir
    static Path tempDir;

    private static ProgressPhotoStorage storage;

    @BeforeAll
    static void setUpAll() throws Exception {
        Path dataDir = tempDir.resolve("data");
        Files.createDirectories(dataDir);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, dataDir.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        storage = new ProgressPhotoStorage();
    }

    @AfterAll
    static void tearDownAll() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    @BeforeEach
    void cleanRows() throws Exception {
        try (Connection connection = Database.getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute("DELETE FROM progress_photo");
        }
    }

    @Test
    @DisplayName("插入后可按 uuid 查询：全部元数据与条件 JSON 往返一致、自增 id 有效")
    void insertsAndFindsByUuid() {
        ProgressPhoto.Condition condition = new ProgressPhoto.Condition("自然光", "正前方", "2m", "晨测");
        ProgressPhoto photo = photo(UUID.randomUUID().toString(), LocalDate.of(2026, 1, 15),
                ProgressPhoto.View.FRONT, condition, "第一张");

        ProgressPhoto stored = storage.insert(photo);
        assertTrue(stored.id() > 0, "插入后应有自增主键");

        Optional<ProgressPhoto> found = storage.findByUuid(stored.uuid());
        assertTrue(found.isPresent());
        ProgressPhoto loaded = found.get();
        assertEquals(stored.id(), loaded.id());
        assertEquals(LocalDate.of(2026, 1, 15), loaded.date());
        assertEquals(ProgressPhoto.View.FRONT, loaded.view());
        assertEquals(condition, loaded.condition());
        assertEquals(condition.lighting(), loaded.condition().lighting());
        assertEquals("photos/vault/" + stored.uuid() + ".fapv", loaded.encryptedPath(),
                "照片加密路径应保留");
        assertEquals("photos/vault/" + stored.uuid() + ".thumb.fapv", loaded.thumbPath());
        assertEquals(640, loaded.width());
        assertEquals(480, loaded.height());
        assertEquals("abc123", loaded.sha256());
        assertEquals("第一张", loaded.note());
        assertNotNull(loaded.createdAt());
        assertNull(loaded.deletedAt());
        assertFalse(loaded.deleted());
    }

    @Test
    @DisplayName("时间轴筛选：日期区间/视角过滤、日期倒序、软删除行默认不返回")
    void listsFilterByDateRangeViewAndExcludeDeleted() {
        ProgressPhoto january = storage.insert(photo(UUID.randomUUID().toString(),
                LocalDate.of(2026, 1, 1), ProgressPhoto.View.FRONT, null, null));
        ProgressPhoto february = storage.insert(photo(UUID.randomUUID().toString(),
                LocalDate.of(2026, 2, 15), ProgressPhoto.View.SIDE, null, null));
        storage.insert(photo(UUID.randomUUID().toString(), LocalDate.of(2026, 3, 1),
                ProgressPhoto.View.FRONT, null, null));

        List<ProgressPhoto> all = storage.listAll();
        assertEquals(3, all.size());
        assertEquals(LocalDate.of(2026, 3, 1), all.get(0).date(), "应按日期倒序");
        assertEquals(LocalDate.of(2026, 1, 1), all.get(2).date());

        List<ProgressPhoto> ranged = storage.list(LocalDate.of(2026, 1, 15),
                LocalDate.of(2026, 3, 15), null);
        assertEquals(2, ranged.size(), "日期区间过滤应排除 1 月 1 日");

        List<ProgressPhoto> fronts = storage.list(null, null, ProgressPhoto.View.FRONT);
        assertEquals(2, fronts.size(), "视角过滤只保留 FRONT");

        assertEquals(1, storage.softDelete(february.uuid(), Instant.now()));
        List<ProgressPhoto> afterDelete = storage.listAll();
        assertEquals(2, afterDelete.size(), "软删除行不应出现在时间轴");
        assertEquals(0, storage.softDelete(february.uuid(), Instant.now()),
                "重复软删除不应刷新删除时间");
        Optional<ProgressPhoto> deleted = storage.findByUuid(february.uuid());
        assertTrue(deleted.isPresent(), "软删除行仍可查到");
        assertNotNull(deleted.get().deletedAt(), "软删除行应带删除时间");
        assertTrue(storage.findByUuid("missing-uuid").isEmpty());
        assertEquals(2, storage.listAll().size());
        assertEquals(LocalDate.of(2026, 1, 1), january.date());
    }

    @Test
    @DisplayName("重复 uuid 拒绝：抛 StorageException、不覆盖原行")
    void duplicateUuidRejected() {
        String uuid = UUID.randomUUID().toString();
        storage.insert(photo(uuid, LocalDate.of(2026, 1, 1), ProgressPhoto.View.FRONT, null, null));

        StorageException failure = assertThrows(StorageException.class, () -> storage.insert(
                photo(uuid, LocalDate.of(2026, 2, 1), ProgressPhoto.View.BACK, null, null)));
        assertTrue(failure.getMessage().contains("uuid"), "重复 uuid 应有明确错误：" + failure.getMessage());
        assertEquals(1, storage.listAll().size(), "重复插入不应产生第二行");
        assertEquals(LocalDate.of(2026, 1, 1),
                storage.findByUuid(uuid).orElseThrow().date(), "原行不应被覆盖");
    }

    @Test
    @DisplayName("软删除后可物理清理索引行；过期软删除行可按截止时间清除")
    void markPurgedAndPurgeSoftDeleted() {
        ProgressPhoto photo = storage.insert(photo(UUID.randomUUID().toString(),
                LocalDate.of(2026, 1, 1), ProgressPhoto.View.SIDE, null, null));
        storage.softDelete(photo.uuid(), Instant.now());
        assertEquals(1, storage.markPurged(photo.uuid()));
        assertTrue(storage.findByUuid(photo.uuid()).isEmpty(), "物理清理后索引行应消失");
        assertEquals(0, storage.markPurged(photo.uuid()), "再次清理应返回 0");

        ProgressPhoto old = storage.insert(photo(UUID.randomUUID().toString(),
                LocalDate.of(2026, 1, 2), ProgressPhoto.View.BACK, null, null));
        storage.softDelete(old.uuid(), Instant.parse("2026-01-01T00:00:00Z"));
        ProgressPhoto fresh = storage.insert(photo(UUID.randomUUID().toString(),
                LocalDate.of(2026, 1, 3), ProgressPhoto.View.BACK, null, null));
        storage.softDelete(fresh.uuid(), Instant.now());
        assertEquals(1, storage.purgeSoftDeletedBefore(Instant.parse("2026-06-01T00:00:00Z")),
                "只应清除截止时间之前的软删除行");
        assertTrue(storage.findByUuid(old.uuid()).isEmpty());
        assertTrue(storage.findByUuid(fresh.uuid()).isPresent(), "未到期的软删除行应保留");
    }

    @Test
    @DisplayName("条件 JSON：中文/引号/换行转义往返一致，缺省字段保持 null")
    void conditionJsonRoundTrip() {
        ProgressPhoto.Condition condition = new ProgressPhoto.Condition(
                "自然光 \"顶灯\"", "正前方", "2m", "第一行\n第二行");
        String json = condition.toJson();
        ProgressPhoto.Condition decoded = ProgressPhoto.Condition.fromJson(json);
        assertEquals(condition, decoded, "条件 JSON 往返应完全一致");
        assertTrue(json.contains("\\\""), "引号应被转义：" + json);

        ProgressPhoto stored = storage.insert(photo(UUID.randomUUID().toString(),
                LocalDate.of(2026, 1, 1), ProgressPhoto.View.OTHER, condition, null));
        ProgressPhoto loaded = storage.findByUuid(stored.uuid()).orElseThrow();
        assertEquals(condition, loaded.condition());

        ProgressPhoto noCondition = storage.insert(photo(UUID.randomUUID().toString(),
                LocalDate.of(2026, 1, 2), ProgressPhoto.View.OTHER, null, null));
        ProgressPhoto loadedNoCondition = storage.findByUuid(noCondition.uuid()).orElseThrow();
        assertNull(loadedNoCondition.condition(), "未记录条件应保持 null，不伪造空对象");
        assertNull(loadedNoCondition.note());
    }

    @Test
    @DisplayName("模型校验：缺 uuid/日期/视角/加密路径/登记时间都明确报错")
    void modelRejectsInvalidRecord() {
        assertThrows(IllegalArgumentException.class, () ->
                new ProgressPhoto(0, " ", LocalDate.now(), ProgressPhoto.View.FRONT, null,
                        "photos/vault/a.fapv", null, null, null, null, null, Instant.now(), null));
        assertThrows(IllegalArgumentException.class, () ->
                new ProgressPhoto(0, UUID.randomUUID().toString(), null, ProgressPhoto.View.FRONT,
                        null, "photos/vault/a.fapv", null, null, null, null, null, Instant.now(), null));
        assertThrows(IllegalArgumentException.class, () ->
                new ProgressPhoto(0, UUID.randomUUID().toString(), LocalDate.now(), null,
                        null, "photos/vault/a.fapv", null, null, null, null, null, Instant.now(), null));
        assertThrows(IllegalArgumentException.class, () ->
                new ProgressPhoto(0, UUID.randomUUID().toString(), LocalDate.now(),
                        ProgressPhoto.View.FRONT, null, " ", null, null, null, null, null,
                        Instant.now(), null));
        assertThrows(IllegalArgumentException.class, () ->
                new ProgressPhoto(0, UUID.randomUUID().toString(), LocalDate.now(),
                        ProgressPhoto.View.FRONT, null, "photos/vault/a.fapv", null, null, null,
                        null, null, null, null));
    }

    private static ProgressPhoto photo(String uuid, LocalDate date, ProgressPhoto.View view,
                                       ProgressPhoto.Condition condition, String note) {
        return new ProgressPhoto(0, uuid, date, view, condition,
                "photos/vault/" + uuid + ".fapv", "photos/vault/" + uuid + ".thumb.fapv",
                640, 480, "abc123", note, Instant.parse("2026-01-01T08:00:00Z"), null);
    }
}
