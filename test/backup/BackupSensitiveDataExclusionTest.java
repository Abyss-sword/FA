package backup;

import static backup.BackupSecurityFixture.AGENT_AUDIT_MARKER;
import static backup.BackupSecurityFixture.API_KEY_MARKER;
import static backup.BackupSecurityFixture.CACHE_MARKER;
import static backup.BackupSecurityFixture.CHAT_FILE_MARKER;
import static backup.BackupSecurityFixture.CHAT_MARKER;
import static backup.BackupSecurityFixture.CHAT_TITLE_MARKER;
import static backup.BackupSecurityFixture.CLOUD_CONFIG_MARKER;
import static backup.BackupSecurityFixture.CLOUD_TOKEN_MARKER;
import static backup.BackupSecurityFixture.DELETED_MEMORY_MARKER;
import static backup.BackupSecurityFixture.DELETED_PHOTO_NOTE_MARKER;
import static backup.BackupSecurityFixture.DRAFT_MARKER;
import static backup.BackupSecurityFixture.IDENTITY_MARKER;
import static backup.BackupSecurityFixture.KEYS_BIN_MARKER;
import static backup.BackupSecurityFixture.LEGACY_PHOTO_MARKER;
import static backup.BackupSecurityFixture.LEGACY_PLAN_MARKER;
import static backup.BackupSecurityFixture.LOG_MARKER;
import static backup.BackupSecurityFixture.MEMORY_MARKER;
import static backup.BackupSecurityFixture.OLD_BACKUP_MARKER;
import static backup.BackupSecurityFixture.ORPHAN_PHOTO_MARKER;
import static backup.BackupSecurityFixture.PHOTO_NOTE_MARKER;
import static backup.BackupSecurityFixture.PREFS_MARKER;
import static backup.BackupSecurityFixture.PROFILE_MARKER;
import static backup.BackupSecurityFixture.RECYCLE_MARKER;
import static backup.BackupSecurityFixture.REFERENCED_PHOTO_MARKER;
import static backup.BackupSecurityFixture.REFERENCED_THUMB_MARKER;
import static backup.BackupSecurityFixture.SOFT_DELETED_PHOTO_MARKER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import application.backup.BackupFileEntry;
import application.backup.BackupScope;
import application.backup.BackupSnapshotService;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A2 敏感数据排除负例：真实临时 SQLite + 真实数据根 + 真实容器加密。
 *
 * <p>证明未经授权的聊天/记忆/照片/缓存内容，以及数据根下的 API Key、身份库、
 * 备份密钥库、云端令牌、日志、旧备份、AI 会话文件都不会进入快照/清单/容器。</p>
 */
class BackupSensitiveDataExclusionTest {

    @TempDir
    Path temp;

    private BackupSecurityFixture fixture;

    @BeforeEach
    void setUp() throws Exception {
        fixture = BackupSecurityFixture.create(temp);
        fixture.seedAll();
    }

    @AfterEach
    void tearDown() {
        fixture.close();
    }

    @Test
    void baseScopeDropsOptionalSensitivePayloadsButKeepsBaseData() throws Exception {
        BackupSnapshotService.BackupSnapshot snapshot = fixture.snapshot(BackupScope.BASE);
        try {
            Path db = snapshot.databaseFile();
            assertEquals(0, BackupSecurityFixture.count(db, "ai_message"));
            assertEquals(0, BackupSecurityFixture.count(db, "ai_conversation"));
            assertEquals(0, BackupSecurityFixture.count(db, "agent_memory"));
            assertEquals(0, BackupSecurityFixture.count(db, "progress_photo"));
            assertEquals(0, BackupSecurityFixture.count(db, "analysis_dataset_snapshot"));
            assertEquals(1, BackupSecurityFixture.count(db, "training_session"));
            assertEquals(1, BackupSecurityFixture.count(db, "body_data"));
            assertEquals(1, BackupSecurityFixture.count(db, "diet_entry"));
            assertEquals(1, BackupSecurityFixture.count(db, "recommendation"));
            assertEquals(1, BackupSecurityFixture.count(db, "action_proposal"));
            assertEquals(2, BackupSecurityFixture.count(db, "audit_event"));
            assertEquals(1, BackupSecurityFixture.count(db, "deleted_item"));
            assertEquals(1, BackupSecurityFixture.count(db, "workout_session_draft"));
            assertEquals(1, BackupSecurityFixture.count(db, "sync_receipt"));
            assertEquals(1, BackupSecurityFixture.count(db, "profile"));

            BackupSecurityFixture.assertTreeFreeOf(db, CHAT_MARKER, CHAT_TITLE_MARKER,
                    MEMORY_MARKER, DELETED_MEMORY_MARKER, PHOTO_NOTE_MARKER,
                    DELETED_PHOTO_NOTE_MARKER, CACHE_MARKER, AGENT_AUDIT_MARKER);
            // Agent 工具审计行保留（审计不可丢），但未授权的工具参数摘要被清空。
            try (var connection = BackupSecurityFixture.open(db);
                 var statement = connection.createStatement();
                 var result = statement.executeQuery("SELECT before_json, after_json "
                         + "FROM audit_event WHERE id = 'audit-agent'")) {
                assertTrue(result.next(), "Agent 工具审计行必须保留");
                assertEquals("{}", result.getString("before_json"));
                assertTrue(result.getString("after_json").contains("ok"));
            }
            BackupSecurityFixture.assertTreeContains(db, RECYCLE_MARKER);
            BackupSecurityFixture.assertTreeContains(db, DRAFT_MARKER);
            BackupSecurityFixture.assertTreeContains(db, PROFILE_MARKER);

            assertFalse(snapshot.manifest().scope().photos());
            assertFalse(snapshot.manifest().photoKeyIncluded());
            assertEquals(1, snapshot.manifest().entries().size());
            assertEquals(BackupFileEntry.Kind.DATABASE, snapshot.manifest().entries().get(0).kind());

            // 暂存目录是内部实现：库文件名为 snapshot.db，打包时才映射为 database/fitness_analyzer.db。
            assertEquals(Set.of("snapshot.db", "backup-manifest.json"),
                    BackupSecurityFixture.relativeFiles(snapshot.stagingDir()));
            BackupSecurityFixture.assertTreeFreeOf(snapshot.stagingDir(),
                    API_KEY_MARKER, PREFS_MARKER, IDENTITY_MARKER, KEYS_BIN_MARKER,
                    CLOUD_TOKEN_MARKER, CHAT_FILE_MARKER, LOG_MARKER, OLD_BACKUP_MARKER,
                    CLOUD_CONFIG_MARKER, LEGACY_PLAN_MARKER, ORPHAN_PHOTO_MARKER,
                    SOFT_DELETED_PHOTO_MARKER, LEGACY_PHOTO_MARKER, REFERENCED_PHOTO_MARKER,
                    AGENT_AUDIT_MARKER);
            String manifestText = java.nio.file.Files.readString(snapshot.manifestFile());
            assertFalse(manifestText.contains("photos/vault"));
            assertFalse(manifestText.contains(CHAT_MARKER));
            assertFalse(manifestText.contains(MEMORY_MARKER));

            Path container = fixture.writeContainer(snapshot, "base.fabin");
            byte[] ciphertext = BackupSecurityFixture.readAll(container);
            for (String marker : new String[] {CHAT_MARKER, CHAT_TITLE_MARKER, MEMORY_MARKER,
                    PHOTO_NOTE_MARKER, REFERENCED_PHOTO_MARKER, RECYCLE_MARKER, DRAFT_MARKER,
                    PROFILE_MARKER, API_KEY_MARKER, KEYS_BIN_MARKER}) {
                assertTrue(BackupSecurityFixture.indexOf(ciphertext,
                        marker.getBytes(java.nio.charset.StandardCharsets.UTF_8)) < 0,
                        "container leaks plaintext marker: " + marker);
            }
            Path extractedDir = temp.resolve("extract-base");
            var extracted = fixture.extract(container, extractedDir);
            assertEquals(Set.of("database/fitness_analyzer.db", "backup-manifest.json"),
                    BackupSecurityFixture.relativeFiles(extracted.rootDir()));
            BackupSecurityFixture.assertTreeFreeOf(extracted.rootDir(), CHAT_MARKER,
                    MEMORY_MARKER, PHOTO_NOTE_MARKER, API_KEY_MARKER, IDENTITY_MARKER,
                    AGENT_AUDIT_MARKER);
        } finally {
            snapshot.deleteStaging();
        }
    }

    @Test
    void fullScopeCopiesOnlyAuthorizedDataAndExcludesSoftDeletedRows() throws Exception {
        BackupSnapshotService.BackupSnapshot snapshot = fixture.snapshot(
                new BackupScope(true, true, true));
        try {
            Path db = snapshot.databaseFile();
            assertEquals(1, BackupSecurityFixture.count(db, "ai_message"));
            assertEquals(1, BackupSecurityFixture.count(db, "ai_conversation"));
            assertEquals(1, BackupSecurityFixture.count(db, "agent_memory"));
            assertEquals(2, BackupSecurityFixture.count(db, "audit_event"));
            assertEquals(1, BackupSecurityFixture.count(db, "progress_photo"));
            assertEquals(0, BackupSecurityFixture.count(db, "analysis_dataset_snapshot"));

            BackupSecurityFixture.assertTreeContains(db, CHAT_MARKER);
            BackupSecurityFixture.assertTreeContains(db, MEMORY_MARKER);
            BackupSecurityFixture.assertTreeContains(db, PHOTO_NOTE_MARKER);
            // 同时授权 AI 聊天 + Agent 记忆时，Agent 工具审计参数按 BASE 审计语义保留。
            BackupSecurityFixture.assertTreeContains(db, AGENT_AUDIT_MARKER);
            BackupSecurityFixture.assertTreeFreeOf(db, DELETED_MEMORY_MARKER,
                    DELETED_PHOTO_NOTE_MARKER, CACHE_MARKER, SOFT_DELETED_PHOTO_MARKER);

            assertTrue(snapshot.manifest().scope().photos());
            assertTrue(snapshot.manifest().photoKeyIncluded());
            Set<String> photoEntries = new TreeSet<>();
            for (BackupFileEntry entry : snapshot.manifest().entries()) {
                if (entry.kind() == BackupFileEntry.Kind.PHOTO
                        || entry.kind() == BackupFileEntry.Kind.PHOTO_KEY) {
                    photoEntries.add(entry.kind() + ":" + entry.path());
                }
            }
            assertEquals(Set.of(
                    "PHOTO:files/photos/vault/photo-1.fapv",
                    "PHOTO:files/photos/vault/photo-1.thumb.fapv",
                    "PHOTO_KEY:files/secrets/photo.key"), photoEntries);

            BackupSecurityFixture.assertTreeContains(snapshot.filesDir(), REFERENCED_PHOTO_MARKER);
            BackupSecurityFixture.assertTreeContains(snapshot.filesDir(), REFERENCED_THUMB_MARKER);
            BackupSecurityFixture.assertTreeFreeOf(snapshot.filesDir(), ORPHAN_PHOTO_MARKER,
                    SOFT_DELETED_PHOTO_MARKER, LEGACY_PHOTO_MARKER);
            assertEquals(Set.of("photos/vault/photo-1.fapv",
                    "photos/vault/photo-1.thumb.fapv", "secrets/photo.key"),
                    BackupSecurityFixture.relativeFiles(snapshot.filesDir()));
            BackupSecurityFixture.assertTreeFreeOf(snapshot.stagingDir(),
                    API_KEY_MARKER, PREFS_MARKER, IDENTITY_MARKER, KEYS_BIN_MARKER,
                    CLOUD_TOKEN_MARKER, CHAT_FILE_MARKER, LOG_MARKER, OLD_BACKUP_MARKER,
                    CLOUD_CONFIG_MARKER, LEGACY_PLAN_MARKER);

            Path container = fixture.writeContainer(snapshot, "full.fabin");
            byte[] ciphertext = BackupSecurityFixture.readAll(container);
            for (String marker : new String[] {CHAT_MARKER, MEMORY_MARKER, PHOTO_NOTE_MARKER,
                    REFERENCED_PHOTO_MARKER, REFERENCED_THUMB_MARKER, PROFILE_MARKER,
                    ORPHAN_PHOTO_MARKER, SOFT_DELETED_PHOTO_MARKER, API_KEY_MARKER}) {
                assertTrue(BackupSecurityFixture.indexOf(ciphertext,
                        marker.getBytes(java.nio.charset.StandardCharsets.UTF_8)) < 0,
                        "container leaks plaintext marker: " + marker);
            }
            Path extractedDir = temp.resolve("extract-full");
            var extracted = fixture.extract(container, extractedDir);
            Set<String> expected = new TreeSet<>(Set.of("database/fitness_analyzer.db",
                    "backup-manifest.json", "files/photos/vault/photo-1.fapv",
                    "files/photos/vault/photo-1.thumb.fapv", "files/secrets/photo.key"));
            assertEquals(expected, BackupSecurityFixture.relativeFiles(extracted.rootDir()));
            BackupSecurityFixture.assertTreeFreeOf(extracted.rootDir(),
                    DELETED_MEMORY_MARKER, DELETED_PHOTO_NOTE_MARKER, CACHE_MARKER,
                    ORPHAN_PHOTO_MARKER, SOFT_DELETED_PHOTO_MARKER, LEGACY_PHOTO_MARKER,
                    API_KEY_MARKER, PREFS_MARKER, IDENTITY_MARKER, KEYS_BIN_MARKER);
        } finally {
            snapshot.deleteStaging();
        }
    }
}
