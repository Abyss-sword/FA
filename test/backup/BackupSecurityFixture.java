package backup;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import application.backup.BackupArchiveCodec;
import application.backup.crypto.BackupKeyBundle;
import application.backup.BackupProgressListener;
import application.backup.BackupScope;
import application.backup.BackupSnapshotService;
import application.backup.CancellationToken;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import storage.Database;
import util.StoragePaths;

/**
 * A2 云备份安全测试夹具：真实临时 SQLite + 临时数据根 + 真实容器加密。
 *
 * <p>不触碰 %APPDATA%、不联网、不使用 DPAPI。每个测试通过 {@link #create(Path)} 得到
 * 隔离的数据根/工作区，结束时 {@link #close()} 恢复静态测试状态。</p>
 */
final class BackupSecurityFixture implements AutoCloseable {

    static final String WORKSPACE_ID = "ws-a2-sec";
    static final String DEFAULT_PROFILE = "00000000-0000-0000-0000-000000000001";

    static final String CHAT_MARKER = "A2-SECRET-CHAT-7f3a91c2";
    static final String CHAT_TITLE_MARKER = "A2-SECRET-CHAT-TITLE-51b8";
    static final String MEMORY_MARKER = "A2-SECRET-MEMORY-2d4e";
    static final String DELETED_MEMORY_MARKER = "A2-SECRET-DELETED-MEMORY-9a01";
    static final String PHOTO_NOTE_MARKER = "A2-PHOTO-NOTE-3c7d";
    static final String DELETED_PHOTO_NOTE_MARKER = "A2-DELETED-PHOTO-NOTE-88ef";
    static final String CACHE_MARKER = "A2-SECRET-CACHE-4b6e";
    static final String API_KEY_MARKER = "A2-SECRET-APIKEY-9f02";
    static final String PREFS_MARKER = "A2-SECRET-PREFS-1c33";
    static final String IDENTITY_MARKER = "A2-SECRET-IDENTITY-77ab";
    static final String KEYS_BIN_MARKER = "A2-SECRET-KEYSBIN-6e10";
    static final String CLOUD_TOKEN_MARKER = "A2-SECRET-TOKEN-5d44";
    static final String CHAT_FILE_MARKER = "A2-SECRET-CHATFILE-2c88";
    static final String LOG_MARKER = "A2-SECRET-LOG-0a77";
    static final String OLD_BACKUP_MARKER = "A2-SECRET-OLDBACKUP-3d19";
    static final String CLOUD_CONFIG_MARKER = "A2-SECRET-CLOUDCONFIG-8b20";
    static final String LEGACY_PLAN_MARKER = "A2-SECRET-LEGACYPLAN-1e05";
    static final String ORPHAN_PHOTO_MARKER = "A2-ORPHAN-PHOTO-BYTES-6a2f";
    static final String SOFT_DELETED_PHOTO_MARKER = "A2-SOFTDEL-PHOTO-BYTES-4c71";
    static final String REFERENCED_PHOTO_MARKER = "A2-REFERENCED-PHOTO-BYTES-90ab";
    static final String REFERENCED_THUMB_MARKER = "A2-REFERENCED-THUMB-BYTES-13ce";
    static final String LEGACY_PHOTO_MARKER = "A2-LEGACY-PHOTO-BYTES-70dd";
    static final String RECYCLE_MARKER = "A2-RECYCLE-LABEL-3b0c";
    static final String DRAFT_MARKER = "A2-DRAFT-PAYLOAD-55d1";
    static final String PROFILE_MARKER = "A2-PROFILE-PREFS-1f42";
    static final String AGENT_AUDIT_MARKER = "A2-SECRET-AGENT-AUDIT-4f88";

    final Path temp;
    final Path dataRoot;
    final Path workspaceDir;

    private BackupSecurityFixture(Path temp, Path dataRoot, Path workspaceDir) {
        this.temp = temp;
        this.dataRoot = dataRoot;
        this.workspaceDir = workspaceDir;
    }

    static BackupSecurityFixture create(Path temp) throws Exception {
        Path dataRoot = temp.resolve("data");
        Path workspaceDir = dataRoot.resolve("workspaces").resolve(WORKSPACE_ID);
        Files.createDirectories(workspaceDir);
        System.setProperty(StoragePaths.DATA_DIR_PROPERTY, workspaceDir.toString());
        StoragePaths.resetForTesting();
        Database.resetForTesting();
        Database.initialize();
        return new BackupSecurityFixture(temp, dataRoot, workspaceDir);
    }

    BackupSnapshotService snapshotService() {
        return new BackupSnapshotService(dataRoot, workspaceDir, WORKSPACE_ID);
    }

    BackupSnapshotService.BackupSnapshot snapshot(BackupScope scope) {
        return snapshotService().create(scope, BackupProgressListener.NOOP, CancellationToken.never());
    }

    BackupKeyBundle testBundle() {
        return new BackupKeyBundle(WORKSPACE_ID, 1, filled(32, 11), filled(32, 23),
                Instant.parse("2026-01-02T03:04:05Z"));
    }

    Path writeContainer(BackupSnapshotService.BackupSnapshot snapshot, String fileName) {
        Path output = dataRoot.resolve(fileName);
        new BackupArchiveCodec().write(snapshot, output, testBundle(),
                BackupProgressListener.NOOP, CancellationToken.never());
        return output;
    }

    BackupArchiveCodec.ExtractedBackup extract(Path container, Path outputDir) {
        return new BackupArchiveCodec().extract(container, testBundle(), outputDir,
                BackupProgressListener.NOOP, CancellationToken.never());
    }

    // ------------------------------------------------------------ seed data

    /** 写入基础范围数据 + 敏感可选数据 + 缓存，用于验证范围过滤。 */
    void seedDatabase() throws Exception {
        exec("INSERT INTO training_plan(name,description) VALUES('A2 计划','')");
        exec("INSERT INTO training_session(user_id,plan_id,training_date,title) "
                + "VALUES(1,1,'2026-12-01','A2 训练')");
        exec("INSERT INTO body_data(user_id,date,weight) VALUES(1,'2026-12-01',80.5)");
        exec("INSERT INTO diet_entry(entry_date,meal,name,calories) VALUES('2026-12-01','午餐','鸡胸',500)");
        // v8 迁移会创建默认 profile 行，这里改为更新而不是插入（避免主键冲突）。
        exec("UPDATE profile SET timezone='Asia/Shanghai', locale='zh-CN', preferences_json='"
                + PROFILE_MARKER + "' WHERE id='00000000-0000-0000-0000-000000000001'");
        exec("INSERT INTO recommendation(id,profile_id,type,payload_json,status) "
                + "VALUES('rec-a2','00000000-0000-0000-0000-000000000001','LOAD','{}','ACTIVE')");
        exec("INSERT INTO action_proposal(id,profile_id,kind,payload_json,payload_hash,state) "
                + "VALUES('prop-a2','00000000-0000-0000-0000-000000000001','LOAD','{}','"
                + "0".repeat(64) + "','ACTIVE')");
        exec("INSERT INTO audit_event(id,at,actor,action,entity,entity_id,before_json,after_json) "
                + "VALUES('audit-a2','2026-12-01T00:00:00Z','user','proposal.apply','plan','p1','{}','{}')");
        // 生产形态的 Agent 工具审计：before_json 是工具参数摘要（可能含对话/记忆上下文）。
        exec("INSERT INTO audit_event(id,at,actor,action,entity,entity_id,before_json,after_json) "
                + "VALUES('audit-agent','2026-12-01T00:00:00Z','agent','AGENT_TOOL_CALL','agent_tool',"
                + "'memory_search','{\"query\":\"" + AGENT_AUDIT_MARKER + "\"}','{\"ok\":true}')");
        exec("INSERT INTO deleted_item(item_type,label,payload) VALUES('training_session','"
                + RECYCLE_MARKER + "','e30=')");
        exec("INSERT INTO workout_session_draft(session_key,plan_name,payload_json) "
                + "VALUES('draft-a2','A2 计划','{\"marker\":\"" + DRAFT_MARKER + "\"}')");
        exec("INSERT INTO sync_receipt(client_id,revision,payload_hash,session_id,plan_name,received_at) "
                + "VALUES('client-a2',1,'" + "a".repeat(64) + "',1,'A2 计划','2026-12-01T00:00:00Z')");
        exec("INSERT INTO sync_conflict(workspace_id,entity_type,entity_id,local_uuid,remote_server_seq,remote_sha256,existing_sha256,reason,created_at) "
                + "VALUES('ws-a2-sec','SESSION','conflict-a2','local-a2',1,'" + "b".repeat(64) + "','" + "c".repeat(64) + "','REMOTE_NEWER','2026-12-01T00:00:00Z')");
        exec("INSERT INTO ai_conversation(plan_name,conversation_id,title) "
                + "VALUES('A2 计划','conv-a2','" + CHAT_TITLE_MARKER + "')");
        exec("INSERT INTO ai_message(conversation_pk,sort_order,role,content) "
                + "VALUES(1,1,'user','" + CHAT_MARKER + "')");
        exec("INSERT INTO agent_memory(id,profile_id,category,memory_key,value,confidence,"
                + "created_at,updated_at,revision) VALUES('mem-a2',"
                + "'00000000-0000-0000-0000-000000000001','PREF','k1','" + MEMORY_MARKER + "',"
                + "'HIGH','2026-12-01T00:00:00Z','2026-12-01T00:00:00Z',1)");
        exec("INSERT INTO agent_memory(id,profile_id,category,memory_key,value,confidence,"
                + "created_at,updated_at,deleted_at,revision) VALUES('mem-deleted-a2',"
                + "'00000000-0000-0000-0000-000000000001','PREF','k2','" + DELETED_MEMORY_MARKER + "',"
                + "'HIGH','2026-12-01T00:00:00Z','2026-12-01T00:00:00Z',"
                + "'2026-12-02T00:00:00Z',2)");
        exec("INSERT INTO analysis_dataset_snapshot(plan_name,plan_uuid,dataset_version,signature,"
                + "counts_json,metrics_json,updated_at) VALUES('A2 计划','', 'v1','sig','{}',"
                + "'[\"" + CACHE_MARKER + "\"]','2026-12-01T00:00:00Z')");
    }

    /** 写入被引用/未引用/软删除/库外照片文件与合法照片密钥。 */
    void seedPhotos() throws Exception {
        write(workspaceDir.resolve("photos/vault/photo-1.fapv"), REFERENCED_PHOTO_MARKER);
        write(workspaceDir.resolve("photos/vault/photo-1.thumb.fapv"), REFERENCED_THUMB_MARKER);
        write(workspaceDir.resolve("photos/vault/orphan.fapv"), ORPHAN_PHOTO_MARKER);
        write(workspaceDir.resolve("photos/vault/soft-deleted.fapv"), SOFT_DELETED_PHOTO_MARKER);
        write(workspaceDir.resolve("photos/legacy-plan/old.jpg"), LEGACY_PHOTO_MARKER);
        byte[] key = new byte[37];
        System.arraycopy("FAPK".getBytes(StandardCharsets.US_ASCII), 0, key, 0, 4);
        key[4] = 1;
        byte[] random = new byte[32];
        new java.security.SecureRandom().nextBytes(random);
        System.arraycopy(random, 0, key, 5, 32);
        Files.createDirectories(workspaceDir.resolve("vault"));
        Files.write(workspaceDir.resolve("vault/photo.key"), key);
        exec("INSERT INTO progress_photo(uuid,photo_date,\"view\",encrypted_path,thumb_path,"
                + "note,created_at) VALUES('photo-1','2026-12-01','FRONT',"
                + "'photos/vault/photo-1.fapv','photos/vault/photo-1.thumb.fapv','"
                + PHOTO_NOTE_MARKER + "','2026-12-01T00:00:00Z')");
        exec("INSERT INTO progress_photo(uuid,photo_date,\"view\",encrypted_path,"
                + "note,created_at,deleted_at) VALUES('photo-soft','2026-11-01','BACK',"
                + "'photos/vault/soft-deleted.fapv','" + DELETED_PHOTO_NOTE_MARKER + "',"
                + "'2026-11-01T00:00:00Z','2026-12-02T00:00:00Z')");
    }

    /**
     * 为逐表矩阵补齐每一张业务表的代表性行（父行已由 {@link #seedDatabase()} 建好，
     * 保持外键可校验）。只被矩阵/全表测试使用，避免改变其它精确行数断言。
     */
    void seedFullMatrix() throws Exception {
        exec("INSERT INTO training_record(id,session_id,exercise_name,rpe,velocity,rest_seconds) "
                + "VALUES(1,1,'A2 卧推',8,0,90)");
        exec("INSERT INTO training_set(record_id,set_order,weight,reps) VALUES(1,1,80.5,8)");
        exec("INSERT INTO plan_exercise(plan_id,sort_order,name,muscle_group,exercise_type) "
                + "VALUES(1,1,'A2 深蹲','LEGS','COMPOUND')");
        exec("INSERT INTO plan_set(plan_id,exercise_name,set_order,weight,reps) "
                + "VALUES(1,'A2 深蹲',1,100,5)");
        exec("INSERT INTO planned_workout(id,plan_name,workout_date,name) "
                + "VALUES(1,'A2 计划','2026-12-05','A2 日程')");
        exec("INSERT INTO planned_workout_exercise(workout_id,sort_order,name,sets,reps) "
                + "VALUES(1,1,'A2 深蹲',3,5)");
        exec("INSERT INTO template(id,name,template_type) VALUES(1,'A2 模板','STRENGTH')");
        exec("INSERT INTO template_exercise(template_id,sort_order,name,muscle_group,exercise_type) "
                + "VALUES(1,1,'A2 硬拉','BACK','COMPOUND')");
        exec("INSERT INTO weekly_plan(plan_name,content,updated_at) "
                + "VALUES('A2 周计划','A2 周内容','2026-12-01T00:00:00Z')");
        exec("INSERT INTO diet_plan(plan_date,meal,food,calories) "
                + "VALUES('2026-12-02','早餐','A2 燕麦',300)");
        exec("INSERT INTO diet_favorite(name,calories) VALUES('A2 鸡胸',200)");
        exec("INSERT INTO plan_version(id,plan_id,plan_uuid,version,created_at,reason,snapshot_json) "
                + "VALUES('pv-a2',1,'plan-uuid-a2',1,'2026-12-01T00:00:00Z','A2 初始化','{}')");
        exec("INSERT INTO cycle(id,plan_uuid,name,weeks,start_date,status,created_at) "
                + "VALUES('cyc-a2','plan-uuid-a2','A2 周期',4,'2026-12-01','ACTIVE',"
                + "'2026-12-01T00:00:00Z')");
        exec("INSERT INTO adaptive_goal(id,profile_id,goal_type,target_metric_id,target_direction,"
                + "created_at,updated_at) VALUES('goal-a2','" + DEFAULT_PROFILE
                + "','STRENGTH','e1rm_squat','UP','2026-12-01T00:00:00Z','2026-12-01T00:00:00Z')");
        exec("INSERT INTO adaptive_policy(id,profile_id,version,goal_type,created_at) "
                + "VALUES('pol-a2','" + DEFAULT_PROFILE + "','v1','STRENGTH',"
                + "'2026-12-01T00:00:00Z')");
        exec("INSERT INTO adaptive_task_run(task_key,profile_id,status) "
                + "VALUES('task-a2','" + DEFAULT_PROFILE + "','IDLE')");
        exec("INSERT INTO adaptive_prescription_snapshot(id,decision_id,workout_uuid,workout_date,"
                + "workout_revision,exercise_name,target_weight_kg,planned_sets,target_reps_min,"
                + "target_reps_max,created_at,payload_json) VALUES('snap-a2','dec-a2','wu-a2',"
                + "'2026-12-05',1,'A2 深蹲',100,3,5,5,'2026-12-01T00:00:00Z','{}')");
        exec("INSERT INTO decision_event(id,profile_id,action,created_at) "
                + "VALUES('dec-a2','" + DEFAULT_PROFILE + "','NO_CHANGE','2026-12-01T00:00:00Z')");
        exec("INSERT INTO outcome_evaluation(id,profile_id,decision_id,expected_metric,"
                + "expected_direction,created_at) VALUES('out-a2','" + DEFAULT_PROFILE
                + "','dec-a2','e1rm_squat','UP','2026-12-01T00:00:00Z')");
        exec("INSERT INTO personal_baseline(id,profile_id,metric_id,created_at) "
                + "VALUES('base-a2','" + DEFAULT_PROFILE + "','e1rm_squat',"
                + "'2026-12-01T00:00:00Z')");
        exec("INSERT INTO migration_log(version,name,applied_at,status,report_json) "
                + "VALUES(99,'a2-matrix','2026-12-01T00:00:00Z','SUCCESS','{}')");
    }

    /** 数据根/工作区下不应被任何备份路径读取的敏感文件。 */
    void seedSensitiveFiles() throws Exception {
        write(workspaceDir.resolve("ai_credential.dat"), API_KEY_MARKER);
        write(workspaceDir.resolve("app_prefs.properties"), "ai.apiKey=" + PREFS_MARKER + "\n");
        write(dataRoot.resolve("identity.db"), IDENTITY_MARKER);
        write(dataRoot.resolve("backup-keys").resolve(WORKSPACE_ID).resolve("keys.bin"),
                KEYS_BIN_MARKER);
        write(dataRoot.resolve("cloud-identity").resolve("account.bin"), CLOUD_TOKEN_MARKER);
        write(workspaceDir.resolve("logs/app.log"), LOG_MARKER);
        write(workspaceDir.resolve("ai_chat_agent/plan.json"), CHAT_FILE_MARKER);
        write(workspaceDir.resolve("ai_chat/plan.log"), CHAT_FILE_MARKER);
        write(workspaceDir.resolve("backups/old.fabin"), OLD_BACKUP_MARKER);
        write(workspaceDir.resolve("backup/cloud-backup.json"), CLOUD_CONFIG_MARKER);
        write(workspaceDir.resolve("training_plans.dat"), LEGACY_PLAN_MARKER);
    }

    void seedAll() throws Exception {
        seedDatabase();
        seedPhotos();
        seedSensitiveFiles();
    }

    // ------------------------------------------------------------ assertions

    static long count(Path db, String table) {
        try (Connection connection = open(db);
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(
                     "SELECT COUNT(*) FROM \"" + table.replace("\"", "\"\"") + "\"")) {
            return result.next() ? result.getLong(1) : 0L;
        } catch (Exception e) {
            throw new IllegalStateException("count failed: " + table, e);
        }
    }

    static Connection open(Path db) throws Exception {
        return DriverManager.getConnection(
                "jdbc:sqlite:" + db.toAbsolutePath().toString().replace('\\', '/'));
    }

    void exec(String sql) throws Exception {
        try (Connection connection = open(workspaceDir.resolve("fitness_analyzer.db"));
             Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    static void write(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    static byte[] filled(int length, int seed) {
        byte[] bytes = new byte[length];
        for (int index = 0; index < length; index++) {
            bytes[index] = (byte) (seed + index);
        }
        return bytes;
    }

    /** 目录内所有普通文件的相对路径（正斜杠，排序）。 */
    static Set<String> relativeFiles(Path root) throws IOException {
        Set<String> files = new TreeSet<>();
        if (!Files.isDirectory(root)) {
            return files;
        }
        try (var stream = Files.walk(root)) {
            stream.filter(Files::isRegularFile).forEach(path -> files.add(
                    root.relativize(path).toString().replace('\\', '/')));
        }
        return files;
    }

    /** 目录内任一文件字节包含 marker 即返回 true（二进制安全，ASCII/UTF-8 子串）。 */
    static boolean treeContains(Path root, String marker) throws IOException {
        if (root == null) {
            return false;
        }
        byte[] needle = marker.getBytes(StandardCharsets.UTF_8);
        if (Files.isRegularFile(root)) {
            return indexOf(Files.readAllBytes(root), needle) >= 0;
        }
        if (!Files.isDirectory(root)) {
            return false;
        }
        try (var stream = Files.walk(root)) {
            for (Path path : stream.filter(Files::isRegularFile).toList()) {
                if (indexOf(Files.readAllBytes(path), needle) >= 0) {
                    return true;
                }
            }
        }
        return false;
    }

    static void assertTreeFreeOf(Path root, String... markers) throws IOException {
        for (String marker : markers) {
            assertFalse(treeContains(root, marker), "sensitive marker leaked: " + marker);
        }
    }

    static void assertTreeContains(Path root, String marker) throws IOException {
        assertTrue(treeContains(root, marker), "expected marker missing: " + marker);
    }

    static byte[] readAll(Path file) throws IOException {
        return Files.readAllBytes(file);
    }

    static List<String> fileNames(Path directory) throws IOException {
        List<String> names = new ArrayList<>();
        if (!Files.isDirectory(directory)) {
            return names;
        }
        try (var stream = Files.list(directory)) {
            stream.forEach(path -> names.add(path.getFileName().toString()));
        }
        names.sort(String::compareTo);
        return names;
    }

    static int indexOf(byte[] haystack, byte[] needle) {
        if (needle.length == 0 || haystack.length < needle.length) {
            return -1;
        }
        outer:
        for (int index = 0; index <= haystack.length - needle.length; index++) {
            for (int offset = 0; offset < needle.length; offset++) {
                if (haystack[index + offset] != needle[offset]) {
                    continue outer;
                }
            }
            return index;
        }
        return -1;
    }

    @Override
    public void close() {
        System.clearProperty(StoragePaths.DATA_DIR_PROPERTY);
        StoragePaths.resetForTesting();
        Database.resetForTesting();
    }
}
