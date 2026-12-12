package backup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import application.backup.BackupArchiveCodec;
import application.backup.BackupException;
import application.backup.BackupIntegrityVerifier;
import application.backup.BackupManifest;
import application.backup.BackupProgressListener;
import application.backup.BackupRestoreCoordinator;
import application.backup.BackupScope;
import application.backup.BackupSnapshotService;
import application.backup.CancellationToken;
import application.backup.LocalBackupService;
import application.backup.crypto.BackupCryptoException;
import application.backup.crypto.BackupKeyBundle;
import application.backup.crypto.EncryptedContainer;
import application.backup.crypto.LocalKeyProtector;
import application.backup.crypto.WorkspaceKeyStore;
import storage.identity.IdentityDatabase;
import application.identity.LocalWorkspace;
import application.identity.WorkspaceRegistry;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import storage.Database;
import util.StoragePaths;

/**
 * 3.5-A 统一备份核心集成测试：真实临时 SQLite + 真实容器加密 + 真实迁移演练。
 *
 * <p>不写 %APPDATA%：每个用例把 StoragePaths 指向 @TempDir 下的工作区，并在结束恢复。</p>
 */
class BackupCoreIntegrationTest {

    @TempDir
    Path temp;

    private Path dataRoot;
    private Path workspaceDir;
    private String workspaceId;

    @BeforeEach
    void setUp() throws Exception {
        dataRoot = temp.resolve("data");
        workspaceDir = dataRoot.resolve("workspaces").resolve("ws-test-workspace");
        Files.createDirectories(workspaceDir);
        workspaceId = "ws-test-workspace";
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, workspaceDir.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        seedSyntheticData();
    }

    @AfterEach
    void tearDown() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }

    @Test
    void baseScopeExcludesOptionalSensitiveTablesAndKeepsCoreRows() {
        BackupSnapshotService service = new BackupSnapshotService(dataRoot, workspaceDir, workspaceId);
        BackupSnapshotService.BackupSnapshot snapshot = service.create(BackupScope.BASE,
                BackupProgressListener.NOOP, CancellationToken.never());
        try {
            Path db = snapshot.databaseFile();
            assertEquals(0, count(db, "ai_message"));
            assertEquals(0, count(db, "ai_conversation"));
            assertEquals(0, count(db, "agent_memory"));
            assertEquals(0, count(db, "progress_photo"));
            assertEquals(2, count(db, "training_session"));
            assertEquals(1, count(db, "body_data"));
            assertEquals(1, count(db, "diet_entry"));
            assertEquals(1, count(db, "recommendation"));
            assertEquals(1, count(db, "action_proposal"));
            assertTrue(snapshot.manifest().entries().stream()
                    .noneMatch(entry -> entry.kind() == application.backup.BackupFileEntry.Kind.PHOTO));
            assertFalse(snapshot.manifest().scope().photos());
        } finally {
            snapshot.deleteStaging();
        }
    }

    @Test
    void optionalScopeIncludesAiMemoryPhotosAndPhotoKey() throws Exception {
        writePhotoFixture();
        BackupSnapshotService service = new BackupSnapshotService(dataRoot, workspaceDir, workspaceId);
        BackupSnapshotService.BackupSnapshot snapshot = service.create(
                new BackupScope(true, true, true), BackupProgressListener.NOOP,
                CancellationToken.never());
        try {
            assertEquals(1, count(snapshot.databaseFile(), "ai_message"));
            assertEquals(1, count(snapshot.databaseFile(), "agent_memory"));
            assertEquals(1, count(snapshot.databaseFile(), "progress_photo"));
            assertTrue(snapshot.manifest().photoKeyIncluded());
            assertTrue(snapshot.manifest().entries().stream()
                    .anyMatch(entry -> entry.kind() == application.backup.BackupFileEntry.Kind.PHOTO));
        } finally {
            snapshot.deleteStaging();
        }
    }

    @Test
    void containerRoundTripAndRestoreToNewWorkspace() throws Exception {
        writePhotoFixture();
        LocalKeyProtector protector = new TestProtector();
        WorkspaceKeyStore keys = new WorkspaceKeyStore(dataRoot, workspaceId, protector);
        BackupKeyBundle bundle = keys.initialize();
        BackupSnapshotService service = new BackupSnapshotService(dataRoot, workspaceDir, workspaceId);
        BackupSnapshotService.BackupSnapshot snapshot = service.create(
                new BackupScope(true, true, true), BackupProgressListener.NOOP,
                CancellationToken.never());
        Path container = dataRoot.resolve("backup.fabin");
        BackupArchiveCodec codec = new BackupArchiveCodec();
        try {
            codec.write(snapshot, container, bundle, BackupProgressListener.NOOP,
                    CancellationToken.never());
        } finally {
            snapshot.deleteStaging();
        }
        assertTrue(Files.size(container) > 100);
        IdentityDatabase identity = new IdentityDatabase(dataRoot.resolve("identity.db"));
        identity.initialize();
        WorkspaceRegistry registry = new WorkspaceRegistry(identity, dataRoot);
        BackupRestoreCoordinator coordinator = new BackupRestoreCoordinator();
        BackupRestoreCoordinator.RestoreSession session = coordinator.prepare(container, bundle,
                dataRoot, BackupProgressListener.NOOP, CancellationToken.never());
        try {
            assertEquals(2, session.preview().tableCounts().get("training_session").intValue());
            LocalWorkspace restored = coordinator.restoreToNewWorkspace(session, registry,
                    "恢复测试工作区", null);
            assertTrue(restored.verified());
            Path restoredDb = restored.directory().resolve("fitness_analyzer.db");
            assertEquals(2, count(restoredDb, "training_session"));
            assertEquals(1, count(restoredDb, "diet_entry"));
            assertTrue(Files.isRegularFile(restored.directory().resolve("photos/vault/photo-1.fapv")));
            assertEquals(37, Files.size(restored.directory().resolve("vault/photo.key")));
            assertTrue(Files.isRegularFile(restored.directory().resolve("restore-info.json")));
        } finally {
            session.close();
        }
    }

    @Test
    void tamperedContainerIsRejected() throws Exception {
        LocalKeyProtector protector = new TestProtector();
        WorkspaceKeyStore keys = new WorkspaceKeyStore(dataRoot, workspaceId, protector);
        BackupKeyBundle bundle = keys.initialize();
        BackupSnapshotService service = new BackupSnapshotService(dataRoot, workspaceDir, workspaceId);
        BackupSnapshotService.BackupSnapshot snapshot = service.create(BackupScope.BASE,
                BackupProgressListener.NOOP, CancellationToken.never());
        Path container = dataRoot.resolve("tampered.fabin");
        try {
            new BackupArchiveCodec().write(snapshot, container, bundle,
                    BackupProgressListener.NOOP, CancellationToken.never());
        } finally {
            snapshot.deleteStaging();
        }
        byte[] bytes = Files.readAllBytes(container);
        bytes[bytes.length / 2] ^= 0x01;
        Files.write(container, bytes);
        BackupException failure = assertThrows(BackupException.class, () ->
                new BackupRestoreCoordinator().prepare(container, bundle, dataRoot,
                        BackupProgressListener.NOOP, CancellationToken.never()));
        assertTrue(failure.code() == BackupException.Code.CORRUPT_CONTAINER
                || failure.code() == BackupException.Code.WRONG_KEY);
    }

    @Test
    void wrongKeyIsRejected() throws Exception {
        WorkspaceKeyStore keys = new WorkspaceKeyStore(dataRoot, workspaceId, new TestProtector());
        BackupKeyBundle bundle = keys.initialize();
        BackupSnapshotService service = new BackupSnapshotService(dataRoot, workspaceDir, workspaceId);
        BackupSnapshotService.BackupSnapshot snapshot = service.create(BackupScope.BASE,
                BackupProgressListener.NOOP, CancellationToken.never());
        Path container = dataRoot.resolve("wrong-key.fabin");
        try {
            new BackupArchiveCodec().write(snapshot, container, bundle,
                    BackupProgressListener.NOOP, CancellationToken.never());
        } finally {
            snapshot.deleteStaging();
        }
        BackupKeyBundle wrong = new BackupKeyBundle(workspaceId, bundle.keyVersion(),
                bundle.copyWmk(), new byte[32], java.time.Instant.now());
        BackupException failure = assertThrows(BackupException.class, () ->
                new BackupRestoreCoordinator().prepare(container, wrong, dataRoot,
                        BackupProgressListener.NOOP, CancellationToken.never()));
        assertEquals(BackupException.Code.WRONG_KEY, failure.code());
    }

    @Test
    void tooNewSchemaIsRejected() throws Exception {
        WorkspaceKeyStore keys = new WorkspaceKeyStore(dataRoot, workspaceId, new TestProtector());
        BackupKeyBundle bundle = keys.initialize();
        BackupSnapshotService service = new BackupSnapshotService(dataRoot, workspaceDir, workspaceId);
        BackupSnapshotService.BackupSnapshot snapshot = service.create(BackupScope.BASE,
                BackupProgressListener.NOOP, CancellationToken.never());
        Path container = dataRoot.resolve("new-schema.fabin");
        try {
            new BackupArchiveCodec().write(snapshot, container, bundle,
                    BackupProgressListener.NOOP, CancellationToken.never());
        } finally {
            snapshot.deleteStaging();
        }
        // 用同一容器不能直接改清单（加密），改为构造一个比当前 Schema 更新的旧版 ZIP 导入。
        Path zip = dataRoot.resolve("newer.zip");
        createLegacyZip(zip, Database.SCHEMA_VERSION + 1);
        BackupException failure = assertThrows(BackupException.class, () ->
                new BackupRestoreCoordinator().prepareLegacyZip(zip, dataRoot,
                        BackupProgressListener.NOOP, CancellationToken.never()));
        assertEquals(BackupException.Code.SCHEMA_TOO_NEW, failure.code());
    }

    @Test
    void overwriteFailureRollsBackCurrentWorkspace() throws Exception {
        LocalKeyProtector protector = new TestProtector();
        WorkspaceKeyStore keys = new WorkspaceKeyStore(dataRoot, workspaceId, protector);
        BackupKeyBundle bundle = keys.initialize();
        BackupSnapshotService service = new BackupSnapshotService(dataRoot, workspaceDir, workspaceId);
        BackupSnapshotService.BackupSnapshot snapshot = service.create(BackupScope.BASE,
                BackupProgressListener.NOOP, CancellationToken.never());
        Path container = dataRoot.resolve("overwrite.fabin");
        try {
            new BackupArchiveCodec().write(snapshot, container, bundle,
                    BackupProgressListener.NOOP, CancellationToken.never());
        } finally {
            snapshot.deleteStaging();
        }
        IdentityDatabase identity = new IdentityDatabase(dataRoot.resolve("identity.db"));
        identity.initialize();
        WorkspaceRegistry registry = new WorkspaceRegistry(identity, dataRoot);
        LocalWorkspace current = registry.adoptWorkspace(workspaceDir, "当前工作区");
        registry.markWorkspaceVerified(current.id(), Database.SCHEMA_VERSION);
        Path preRestore = dataRoot.resolve("pre-restore.fabin");
        Files.write(preRestore, "pre-restore-backup".getBytes(StandardCharsets.UTF_8));
        BackupRestoreCoordinator coordinator = new BackupRestoreCoordinator();
        BackupRestoreCoordinator.RestoreSession session = coordinator.prepare(container, bundle,
                dataRoot, BackupProgressListener.NOOP, CancellationToken.never());
        try (Connection connection = open(workspaceDir.resolve("fitness_analyzer.db"))) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE IF NOT EXISTS marker(value TEXT)");
                statement.execute("INSERT INTO marker(value) VALUES('before-restore')");
            }
        }
        BackupException failure = assertThrows(BackupException.class, () ->
                coordinator.overwriteCurrentWorkspace(session, registry, current, preRestore,
                        new BackupRestoreCoordinator.RestoreFaultInjector() {
                            @Override
                            public void afterSwap() {
                                throw new IllegalStateException("injected failure");
                            }
                        }));
        assertNotNull(failure);
        session.close();
        try (Connection connection = open(workspaceDir.resolve("fitness_analyzer.db"));
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SELECT value FROM marker LIMIT 1")) {
            assertTrue(result.next());
            assertEquals("before-restore", result.getString(1));
        }
    }

    @Test
    void legacyZipTraversalAndBombAreRejected() throws Exception {
        Path traversal = dataRoot.resolve("traversal.zip");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(traversal))) {
            zip.putNextEntry(new ZipEntry("../fitness_analyzer.db"));
            zip.write("x".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        BackupException failure = assertThrows(BackupException.class, () ->
                new BackupRestoreCoordinator().prepareLegacyZip(traversal, dataRoot,
                        BackupProgressListener.NOOP, CancellationToken.never()));
        assertEquals(BackupException.Code.INTEGRITY_FAILED, failure.code());

        Path bomb = dataRoot.resolve("bomb.zip");
        byte[] zeros = new byte[4 * 1024 * 1024];
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(bomb))) {
            zip.putNextEntry(new ZipEntry("fitness_analyzer.db"));
            zip.write(zeros);
            zip.closeEntry();
        }
        BackupException bombFailure = assertThrows(BackupException.class, () ->
                new BackupRestoreCoordinator().prepareLegacyZip(bomb, dataRoot,
                        BackupProgressListener.NOOP, CancellationToken.never()));
        assertTrue(bombFailure.code() == BackupException.Code.INTEGRITY_FAILED
                || bombFailure.code() == BackupException.Code.SCHEMA_TOO_OLD);
    }

    @Test
    void preCancelledSnapshotCleansStaging() {
        BackupSnapshotService service = new BackupSnapshotService(dataRoot, workspaceDir, workspaceId);
        CancellationToken cancel = new CancellationToken();
        cancel.cancel();
        assertThrows(BackupException.class, () -> service.create(BackupScope.BASE,
                BackupProgressListener.NOOP, cancel));
        try (var stream = Files.list(application.backup.BackupPaths.stagingRoot(dataRoot))) {
            assertTrue(stream.findAny().isEmpty());
        } catch (java.io.IOException e) {
            throw new RuntimeException(e);
        }
    }

    // ---------------------------------------------------------------- helpers

    private void writePhotoFixture() throws Exception {
        Files.createDirectories(workspaceDir.resolve("photos/vault"));
        Files.write(workspaceDir.resolve("photos/vault/photo-1.fapv"),
                "encrypted-photo".getBytes(StandardCharsets.UTF_8));
        Files.createDirectories(workspaceDir.resolve("vault"));
        byte[] key = new byte[37];
        System.arraycopy("FAPK".getBytes(StandardCharsets.US_ASCII), 0, key, 0, 4);
        key[4] = 1;
        byte[] random = new byte[32];
        new java.security.SecureRandom().nextBytes(random);
        System.arraycopy(random, 0, key, 5, 32);
        Files.write(workspaceDir.resolve("vault/photo.key"), key);
        try (Connection connection = open(workspaceDir.resolve("fitness_analyzer.db"))) {
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO progress_photo(uuid,photo_date,\"view\",encrypted_path,sha256,created_at) "
                            + "VALUES(?,?,?,?,?,?)")) {
                statement.setString(1, "photo-1");
                statement.setString(2, "2026-12-01");
                statement.setString(3, "FRONT");
                statement.setString(4, "photos/vault/photo-1.fapv");
                statement.setString(5, "0".repeat(64));
                statement.setString(6, "2026-12-01T00:00:00Z");
                statement.executeUpdate();
            }
        }
    }

    private void seedSyntheticData() throws Exception {
        try (Connection connection = open(workspaceDir.resolve("fitness_analyzer.db"))) {
            try (Statement statement = connection.createStatement()) {
                statement.execute("INSERT INTO training_plan(name,description) VALUES('测试计划','')");
                statement.execute("INSERT INTO training_session(user_id,plan_id,training_date,title) "
                        + "VALUES(1,1,'2026-12-01','腿')");
                statement.execute("INSERT INTO training_session(user_id,plan_id,training_date,title) "
                        + "VALUES(1,1,'2026-12-03','推')");
                statement.execute("INSERT INTO training_record(session_id,exercise_name) VALUES(1,'深蹲')");
                statement.execute("INSERT INTO training_set(record_id,set_order,weight,reps) VALUES(1,1,100,5)");
                statement.execute("INSERT INTO body_data(user_id,date,weight) VALUES(1,'2026-12-01',80.5)");
                statement.execute("INSERT INTO diet_entry(entry_date,meal,name,calories,protein,carbs,fat) "
                        + "VALUES('2026-12-01','午餐','鸡胸',500,50,20,10)");
                statement.execute("INSERT INTO recommendation(id,profile_id,type,payload_json,status) "
                        + "VALUES('rec-1','00000000-0000-0000-0000-000000000001','LOAD','{}','ACTIVE')");
                statement.execute("INSERT INTO action_proposal(id,profile_id,kind,payload_json,payload_hash,state) "
                        + "VALUES('prop-1','00000000-0000-0000-0000-000000000001','LOAD','{}','"
                        + "0".repeat(64) + "','ACTIVE')");
                statement.execute("INSERT INTO ai_conversation(plan_name,conversation_id,title) "
                        + "VALUES('测试计划','conv-1','聊天')");
                statement.execute("INSERT INTO ai_message(conversation_pk,sort_order,role,content) "
                        + "VALUES(1,1,'user','聊天内容')");
                statement.execute("INSERT INTO agent_memory(id,profile_id,category,memory_key,value,"
                        + "confidence,created_at,updated_at,revision) "
                        + "VALUES('mem-1','00000000-0000-0000-0000-000000000001','PREF','k','v',"
                        + "'HIGH','2026-12-01T00:00:00Z','2026-12-01T00:00:00Z',1)");
            }
        }
    }

    private static void createLegacyZip(Path zipFile, int schema) throws Exception {
        Path db = Files.createTempFile("legacy-", ".db");
        try (Connection connection = DriverManager.getConnection(
                "jdbc:sqlite:" + db.toAbsolutePath().toString().replace('\\', '/'));
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE t(x INTEGER)");
            statement.execute("PRAGMA user_version = " + schema);
        }
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(zipFile))) {
            zip.putNextEntry(new ZipEntry("fitness_analyzer.db"));
            zip.write(Files.readAllBytes(db));
            zip.closeEntry();
        }
        Files.deleteIfExists(db);
    }

    private static long count(Path db, String table) {
        try (Connection connection = open(db);
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SELECT COUNT(*) FROM \"" + table + "\"")) {
            return result.next() ? result.getLong(1) : 0;
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static Connection open(Path db) throws Exception {
        return DriverManager.getConnection(
                "jdbc:sqlite:" + db.toAbsolutePath().toString().replace('\\', '/'));
    }

    /** 测试用密钥保护器：AES-GCM 固定测试密钥，仅用于测试隔离。 */
    private static final class TestProtector implements LocalKeyProtector {
        private static final byte[] KEY = "0123456789abcdef0123456789abcdef"
                .getBytes(StandardCharsets.US_ASCII);

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public String name() {
            return "test-protector";
        }

        @Override
        public byte[] protect(byte[] plaintext) {
            try {
                byte[] iv = new byte[12];
                new java.security.SecureRandom().nextBytes(iv);
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(KEY, "AES"),
                        new GCMParameterSpec(128, iv));
                byte[] ciphertext = cipher.doFinal(plaintext);
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                out.write(iv);
                out.write(ciphertext);
                return out.toByteArray();
            } catch (Exception e) {
                throw new BackupCryptoException(BackupCryptoException.Code.INVALID_ARGUMENT,
                        "测试保护失败", e);
            }
        }

        @Override
        public byte[] unprotect(byte[] blob) {
            try {
                byte[] iv = java.util.Arrays.copyOfRange(blob, 0, 12);
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(KEY, "AES"),
                        new GCMParameterSpec(128, iv));
                return cipher.doFinal(blob, 12, blob.length - 12);
            } catch (Exception e) {
                throw new BackupCryptoException(BackupCryptoException.Code.CORRUPT_CONTAINER,
                        "测试解保护失败", e);
            }
        }
    }
}

