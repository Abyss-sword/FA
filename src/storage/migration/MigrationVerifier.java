package storage.migration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import storage.StorageException;

/**
 * 迁移校验器：只读取数据库，检查 schema v8/v9/v10/v11 的关键不变量与迁移日志。
 *
 * <p>检查内容：</p>
 * <ul>
 *   <li>v8/v9/v10/v11 表/列/索引是否存在；</li>
 *   <li>v11 Agent 记忆：身份字段非空、revision >= 1、唯一索引存在；</li>
 *   <li>关键表 uuid 非空、格式合法、表内唯一（部分唯一索引之外再做一次逻辑校验）；</li>
 *   <li>profile_id 非空且指向真实档案（默认档案必须存在）；</li>
 *   <li>计划版本快照：引用真实计划、version 从 1 开始、快照非空；</li>
 *   <li>planned_workout 的 state/revision 默认值；</li>
 *   <li>逻辑外键孤儿（session→plan、set→record、plan_version→plan 等）与 SQLite 声明的外键；</li>
 *   <li>migration_log 中每个已应用版本都有成功记录。</li>
 * </ul>
 *
 * <p>校验失败只返回问题列表，不修改数据库；{@link #verifyOrThrow(Connection)} 用于迁移流程中失败即回滚。</p>
 */
public final class MigrationVerifier {

    /** 迁移起点版本；v1–v7 由 Database 内联迁移负责，不写 migration_log。 */
    public static final int FIRST_MIGRATION_VERSION = 8;

    private static final String DEFAULT_PROFILE_ID = storage.Database.DEFAULT_PROFILE_ID;

    /** 需要稳定 UUID 的表（v8 回填并加部分唯一索引）。 */
    public static final List<String> UUID_TABLES = List.of(
            "training_plan", "training_session", "training_set", "diet_entry", "body_data",
            "template", "planned_workout");

    /** 需要归属默认档案的表。 */
    public static final List<String> PROFILE_TABLES = List.of(
            "training_plan", "training_session", "diet_entry", "body_data", "planned_workout");

    private static final List<String> V8_TABLES = List.of(
            "profile", "plan_version", "cycle", "recommendation", "action_proposal",
            "audit_event", "migration_log");

    /** v9（EX-01 动作库）表。 */
    private static final List<String> V9_TABLES = List.of(
            "exercise", "exercise_alias", "exercise_muscle", "exercise_alternative",
            "exercise_guide");

    /** v10（PH-01 加密照片库）表。 */
    private static final List<String> V10_TABLES = List.of("progress_photo");

    /** v10 照片索引表必需列（与 V10PhotoMigration 建表语句保持一致）。 */
    private static final List<String[]> V10_REQUIRED_COLUMNS = List.of(
            new String[] {"progress_photo", "uuid"},
            new String[] {"progress_photo", "photo_date"},
            new String[] {"progress_photo", "view"},
            new String[] {"progress_photo", "condition_json"},
            new String[] {"progress_photo", "encrypted_path"},
            new String[] {"progress_photo", "thumb_path"},
            new String[] {"progress_photo", "width"},
            new String[] {"progress_photo", "height"},
            new String[] {"progress_photo", "sha256"},
            new String[] {"progress_photo", "note"},
            new String[] {"progress_photo", "created_at"},
            new String[] {"progress_photo", "deleted_at"});

    /** v10 照片索引必需索引。 */
    private static final List<String> V10_REQUIRED_INDEXES = List.of(
            V10PhotoMigration.INDEX_DATE, V10PhotoMigration.INDEX_VIEW);

    /** 照片视角合法取值（与 model.ProgressPhoto.View 保持一致）。 */
    private static final List<String> PHOTO_VIEWS = List.of("FRONT", "SIDE", "BACK", "OTHER");

    /** v11（M4 MEM-01 Agent 长期记忆）表。 */
    private static final List<String> V11_TABLES = List.of(V11AgentMemoryMigration.TABLE);

    /** v11 记忆表必需列（与 V11AgentMemoryMigration 建表语句保持一致）。 */
    private static final List<String[]> V11_REQUIRED_COLUMNS = List.of(
            new String[] {"agent_memory", "id"},
            new String[] {"agent_memory", "profile_id"},
            new String[] {"agent_memory", "category"},
            new String[] {"agent_memory", "memory_key"},
            new String[] {"agent_memory", "value"},
            new String[] {"agent_memory", "source"},
            new String[] {"agent_memory", "confidence"},
            new String[] {"agent_memory", "created_at"},
            new String[] {"agent_memory", "updated_at"},
            new String[] {"agent_memory", "deleted_at"},
            new String[] {"agent_memory", "revision"});

    /** v11 记忆表必需索引。 */
    private static final List<String> V11_REQUIRED_INDEXES = List.of(
            V11AgentMemoryMigration.INDEX_UNIQUE, V11AgentMemoryMigration.INDEX_PROFILE);

    /** v12 同步收据表。 */
    private static final List<String> V12_TABLES = List.of(V12SyncReceiptMigration.TABLE);

    private static final List<String[]> V12_REQUIRED_COLUMNS = List.of(
            new String[] {"sync_receipt", "client_id"},
            new String[] {"sync_receipt", "revision"},
            new String[] {"sync_receipt", "payload_hash"},
            new String[] {"sync_receipt", "session_id"},
            new String[] {"sync_receipt", "plan_name"},
            new String[] {"sync_receipt", "received_at"});

    private static final List<String> V12_REQUIRED_INDEXES = List.of(
            V12SyncReceiptMigration.INDEX_HASH, V12SyncReceiptMigration.INDEX_SESSION);

    /** v13 自适应闭环表。 */
    private static final List<String> V13_TABLES = List.of(
            V13AdaptiveMigration.GOAL_TABLE, V13AdaptiveMigration.BASELINE_TABLE,
            V13AdaptiveMigration.DECISION_TABLE, V13AdaptiveMigration.OUTCOME_TABLE,
            V13AdaptiveMigration.POLICY_TABLE, V13AdaptiveMigration.SNAPSHOT_TABLE);

    private static final List<String[]> V13_REQUIRED_COLUMNS = List.of(
            new String[] {"adaptive_goal", "id"},
            new String[] {"adaptive_goal", "goal_type"},
            new String[] {"adaptive_goal", "target_metric_id"},
            new String[] {"adaptive_goal", "target_direction"},
            new String[] {"adaptive_goal", "target_scope"},
            new String[] {"adaptive_goal", "state"},
            new String[] {"adaptive_goal", "revision"},
            new String[] {"personal_baseline", "id"},
            new String[] {"personal_baseline", "metric_id"},
            new String[] {"personal_baseline", "value"},
            new String[] {"personal_baseline", "sample_count"},
            new String[] {"personal_baseline", "completeness"},
            new String[] {"decision_event", "id"},
            new String[] {"decision_event", "action"},
            new String[] {"decision_event", "created_at"},
            new String[] {"outcome_evaluation", "id"},
            new String[] {"outcome_evaluation", "decision_id"},
            new String[] {"outcome_evaluation", "status"},
            new String[] {"adaptive_policy", "id"},
            new String[] {"adaptive_policy", "goal_type"},
            new String[] {"adaptive_policy", "allowed_actions_json"},
            new String[] {"analysis_dataset_snapshot", "plan_name"},
            new String[] {"analysis_dataset_snapshot", "dataset_version"},
            new String[] {"analysis_dataset_snapshot", "signature"},
            new String[] {"training_record", "uuid"});

    private static final List<String[]> V14_REQUIRED_COLUMNS = List.<String[]>of(
            new String[] {"analysis_dataset_snapshot", "dataset_blob"});

    /** v15 自适应硬化：新增表/列/索引。 */
    private static final List<String> V15_TABLES = List.of(V15AdaptiveHardeningMigration.TASK_RUN_TABLE);

    private static final List<String[]> V15_REQUIRED_COLUMNS = List.of(
            new String[] {"adaptive_goal", "target_unit"},
            new String[] {"adaptive_goal", "target_range_low"},
            new String[] {"adaptive_goal", "target_range_high"},
            new String[] {"adaptive_goal", "min_meaningful_change"},
            new String[] {"adaptive_goal", "achievement_state"},
            new String[] {"adaptive_goal", "achieved_at"},
            new String[] {"adaptive_goal", "goal_version"},
            new String[] {"personal_baseline", "goal_id"},
            new String[] {"personal_baseline", "goal_revision"},
            new String[] {"personal_baseline", "dataset_version"},
            new String[] {"decision_event", "metric_id"},
            new String[] {"decision_event", "metric_value"},
            new String[] {"decision_event", "metric_unit"},
            new String[] {"decision_event", "metric_window"},
            new String[] {"decision_event", "baseline_value"},
            new String[] {"decision_event", "dataset_version"},
            new String[] {"decision_event", "confidence"},
            new String[] {"decision_event", "rationale"},
            new String[] {"decision_event", "evidence_json"},
            new String[] {"decision_event", "goal_revision"},
            new String[] {"decision_event", "policy_params_json"},
            new String[] {"decision_event", "suggested_direction"},
            new String[] {"outcome_evaluation", "goal_revision"},
            new String[] {"outcome_evaluation", "expected_target_value"},
            new String[] {"outcome_evaluation", "expected_range_low"},
            new String[] {"outcome_evaluation", "expected_range_high"},
            new String[] {"outcome_evaluation", "min_meaningful_change"},
            new String[] {"outcome_evaluation", "baseline_value"},
            new String[] {"outcome_evaluation", "dataset_version"},
            new String[] {"outcome_evaluation", "execution_state"},
            new String[] {"outcome_evaluation", "observed_window_start"},
            new String[] {"outcome_evaluation", "observed_window_end"},
            new String[] {"outcome_evaluation", "evaluated_at"},
            new String[] {"outcome_evaluation", "evidence_json"},
            new String[] {"outcome_evaluation", "policy_version"},
            new String[] {"adaptive_policy", "evaluation_window_days"},
            new String[] {"analysis_dataset_snapshot", "dataset_json"},
            new String[] {"analysis_dataset_snapshot", "payload_format"},
            new String[] {"analysis_dataset_snapshot", "schema_version"},
            new String[] {"analysis_dataset_snapshot", "payload_sha256"},
            new String[] {"analysis_dataset_snapshot", "payload_bytes"},
            new String[] {"analysis_dataset_snapshot", "record_count"},
            new String[] {"analysis_dataset_snapshot", "source"},
            new String[] {"analysis_dataset_snapshot", "generated_at"},
            new String[] {"action_proposal", "decision_id"},
            new String[] {"action_proposal", "goal_id"},
            new String[] {"action_proposal", "goal_revision"},
            new String[] {"action_proposal", "evidence_json"},
            new String[] {"action_proposal", "policy_version"},
            new String[] {"action_proposal", "origin"},
            new String[] {"action_proposal", "parent_proposal_id"},
            new String[] {"adaptive_task_run", "task_key"},
            new String[] {"adaptive_task_run", "status"},
            new String[] {"adaptive_task_run", "attempts"});

    private static final List<String> V15_REQUIRED_INDEXES = List.of(
            V15AdaptiveHardeningMigration.INDEX_PROPOSAL_DECISION,
            V15AdaptiveHardeningMigration.INDEX_OUTCOME_PROFILE_STATUS,
            V15AdaptiveHardeningMigration.INDEX_DECISION_PROFILE_ACTION,
            V15AdaptiveHardeningMigration.INDEX_GOAL_PROFILE_STATE);

    /** v16 结果评价范围快照。 */
    private static final List<String[]> V16_REQUIRED_COLUMNS = List.of(
            new String[] {"decision_event", "metric_scope"},
            new String[] {"outcome_evaluation", "expected_scope"});

    /** v17 干预改善与目标达成拆分。 */
    private static final List<String[]> V17_REQUIRED_COLUMNS = List.of(
            new String[] {"outcome_evaluation", "intervention_delta"},
            new String[] {"outcome_evaluation", "goal_achievement"});

    /** v18 执行时间分解与手动观测来源。 */
    private static final List<String[]> V18_REQUIRED_COLUMNS = List.of(
            new String[] {"outcome_evaluation", "decision_at"},
            new String[] {"outcome_evaluation", "applied_at"},
            new String[] {"outcome_evaluation", "executed_at"},
            new String[] {"outcome_evaluation", "observation_source"});

    /** v19 稳定来源关联、处方快照与执行宽限。 */
    private static final List<String[]> V19_REQUIRED_COLUMNS = List.of(
            new String[] {"training_session", "source_workout_uuid"},
            new String[] {"training_session", "source_prescription_revision"},
            new String[] {"outcome_evaluation", "execution_deadline"},
            new String[] {V19StableExecutionLinkMigration.SNAPSHOT_TABLE, "decision_id"},
            new String[] {V19StableExecutionLinkMigration.SNAPSHOT_TABLE, "exercise_id"},
            new String[] {V19StableExecutionLinkMigration.SNAPSHOT_TABLE, "target_reps_max"});

    /** v20 计划日期/实际训练日期分离。 */
    private static final List<String[]> V20_REQUIRED_COLUMNS = List.<String[]>of(
            new String[] {"training_session", V20WorkoutSourceDateMigration.COLUMN});

    private static final List<String> V13_REQUIRED_INDEXES = List.of(
            V13AdaptiveMigration.INDEX_RECORD_UUID, V13AdaptiveMigration.INDEX_GOAL_PROFILE,
            V13AdaptiveMigration.INDEX_BASELINE_LOOKUP, V13AdaptiveMigration.INDEX_DECISION_GOAL,
            V13AdaptiveMigration.INDEX_OUTCOME_DECISION, V13AdaptiveMigration.INDEX_POLICY_GOAL);

    private static final List<String[]> V9_REQUIRED_COLUMNS = List.of(
            new String[] {"exercise", "exercise_id"},
            new String[] {"exercise", "name_zh"},
            new String[] {"exercise", "tracking_type"},
            new String[] {"exercise", "source"},
            new String[] {"exercise", "custom_flag"},
            new String[] {"exercise_alias", "normalized"},
            new String[] {"exercise_muscle", "role"},
            new String[] {"exercise_guide", "match_type"},
            new String[] {"plan_exercise", "exercise_id"},
            new String[] {"training_record", "exercise_id"});

    private static final List<String> V9_REQUIRED_INDEXES = List.of(
            "idx_exercise_alias_normalized", "idx_exercise_tracking_type",
            "idx_exercise_equipment", "idx_plan_exercise_exercise_id",
            "idx_training_record_exercise_id", "idx_exercise_muscle_group");

    private static final List<String[]> REQUIRED_COLUMNS = List.of(
            new String[] {"training_plan", "uuid"},
            new String[] {"training_plan", "profile_id"},
            new String[] {"training_session", "uuid"},
            new String[] {"training_session", "profile_id"},
            new String[] {"training_set", "uuid"},
            new String[] {"diet_entry", "uuid"},
            new String[] {"diet_entry", "profile_id"},
            new String[] {"body_data", "uuid"},
            new String[] {"body_data", "profile_id"},
            new String[] {"template", "uuid"},
            new String[] {"planned_workout", "uuid"},
            new String[] {"planned_workout", "profile_id"},
            new String[] {"planned_workout", "plan_version_id"},
            new String[] {"planned_workout", "prescription_json"},
            new String[] {"planned_workout", "state"},
            new String[] {"planned_workout", "revision"});

    private static final List<String> REQUIRED_INDEXES = List.of(
            "ux_training_plan_uuid", "ux_training_session_uuid", "ux_training_set_uuid",
            "ux_diet_entry_uuid", "ux_body_data_uuid", "ux_template_uuid", "ux_planned_workout_uuid",
            "idx_cycle_plan_uuid", "idx_recommendation_profile_status",
            "idx_action_proposal_profile_state", "idx_audit_event_at",
            "idx_session_profile_date", "idx_diet_profile_date", "idx_body_profile_date",
            "idx_planned_workout_profile_date");

    /** 一条逻辑外键检查：描述 + 返回孤儿行数的 SQL。 */
    private record OrphanCheck(String description, String sql) {
    }

    private static final List<OrphanCheck> ORPHAN_CHECKS = List.of(
            new OrphanCheck("training_session.plan_id -> training_plan.id",
                    "SELECT COUNT(*) FROM training_session s LEFT JOIN training_plan p"
                            + " ON p.id = s.plan_id WHERE p.id IS NULL"),
            new OrphanCheck("training_record.session_id -> training_session.id",
                    "SELECT COUNT(*) FROM training_record r LEFT JOIN training_session s"
                            + " ON s.id = r.session_id WHERE s.id IS NULL"),
            new OrphanCheck("training_set.record_id -> training_record.id",
                    "SELECT COUNT(*) FROM training_set t LEFT JOIN training_record r"
                            + " ON r.id = t.record_id WHERE r.id IS NULL"),
            new OrphanCheck("plan_exercise.plan_id -> training_plan.id",
                    "SELECT COUNT(*) FROM plan_exercise e LEFT JOIN training_plan p"
                            + " ON p.id = e.plan_id WHERE p.id IS NULL"),
            new OrphanCheck("plan_set.plan_id -> training_plan.id",
                    "SELECT COUNT(*) FROM plan_set s LEFT JOIN training_plan p"
                            + " ON p.id = s.plan_id WHERE p.id IS NULL"),
            new OrphanCheck("planned_workout_exercise.workout_id -> planned_workout.id",
                    "SELECT COUNT(*) FROM planned_workout_exercise e LEFT JOIN planned_workout w"
                            + " ON w.id = e.workout_id WHERE w.id IS NULL"),
            new OrphanCheck("template_exercise.template_id -> template.id",
                    "SELECT COUNT(*) FROM template_exercise e LEFT JOIN template t"
                            + " ON t.id = e.template_id WHERE t.id IS NULL"),
            new OrphanCheck("ai_message.conversation_pk -> ai_conversation.id",
                    "SELECT COUNT(*) FROM ai_message m LEFT JOIN ai_conversation c"
                            + " ON c.id = m.conversation_pk WHERE c.id IS NULL"),
            new OrphanCheck("plan_version.plan_uuid -> training_plan.uuid",
                    "SELECT COUNT(*) FROM plan_version v LEFT JOIN training_plan p"
                            + " ON p.uuid = v.plan_uuid WHERE v.plan_uuid IS NOT NULL AND p.id IS NULL"),
            new OrphanCheck("cycle.plan_uuid -> training_plan.uuid",
                    "SELECT COUNT(*) FROM cycle c LEFT JOIN training_plan p"
                            + " ON p.uuid = c.plan_uuid WHERE c.plan_uuid IS NOT NULL AND p.id IS NULL"),
            new OrphanCheck("cycle.plan_version_id -> plan_version.id",
                    "SELECT COUNT(*) FROM cycle c LEFT JOIN plan_version v"
                            + " ON v.id = c.plan_version_id WHERE c.plan_version_id IS NOT NULL AND v.id IS NULL"),
            new OrphanCheck("plan_exercise.exercise_id -> exercise.exercise_id",
                    "SELECT COUNT(*) FROM plan_exercise e LEFT JOIN exercise x"
                            + " ON x.exercise_id = e.exercise_id"
                            + " WHERE e.exercise_id IS NOT NULL AND x.exercise_id IS NULL"),
            new OrphanCheck("training_record.exercise_id -> exercise.exercise_id",
                    "SELECT COUNT(*) FROM training_record r LEFT JOIN exercise x"
                            + " ON x.exercise_id = r.exercise_id"
                            + " WHERE r.exercise_id IS NOT NULL AND x.exercise_id IS NULL"),
            new OrphanCheck("exercise_alias.exercise_id -> exercise.exercise_id",
                    "SELECT COUNT(*) FROM exercise_alias a LEFT JOIN exercise x"
                            + " ON x.exercise_id = a.exercise_id WHERE x.exercise_id IS NULL"),
            new OrphanCheck("exercise_muscle.exercise_id -> exercise.exercise_id",
                    "SELECT COUNT(*) FROM exercise_muscle m LEFT JOIN exercise x"
                            + " ON x.exercise_id = m.exercise_id WHERE x.exercise_id IS NULL"),
            new OrphanCheck("exercise_alternative.alternative_id -> exercise.exercise_id",
                    "SELECT COUNT(*) FROM exercise_alternative a LEFT JOIN exercise x"
                            + " ON x.exercise_id = a.alternative_id WHERE x.exercise_id IS NULL"),
            new OrphanCheck("exercise.parent_exercise_id -> exercise.exercise_id",
                    "SELECT COUNT(*) FROM exercise e LEFT JOIN exercise p"
                            + " ON p.exercise_id = e.parent_exercise_id"
                            + " WHERE e.parent_exercise_id IS NOT NULL AND p.exercise_id IS NULL"),
            new OrphanCheck("exercise_guide.exercise_id -> exercise.exercise_id",
                    "SELECT COUNT(*) FROM exercise_guide g LEFT JOIN exercise x"
                            + " ON x.exercise_id = g.exercise_id WHERE x.exercise_id IS NULL"));

    /**
     * 迁移前已存在的孤儿数据基线（在迁移前一致性快照上采集）。
     *
     * <p>真实用户的旧库可能带着历史遗留的孤儿行（旧版本允许删除计划/会话但未级联清理，
     * 或手工改过库）。这些行在迁移前就存在，迁移本身无法凭空修复；若把“迁移前已存在”
     * 等同“迁移失败”，用户升级会永久卡死。因此：</p>
     * <ul>
     *   <li>逻辑孤儿：按检查项记录既有行数，迁移后只要不超过基线就放行（写入报告告警）；</li>
     *   <li>声明外键孤儿：记录（table, rowid, parent, fkid）精确身份，只放行基线内的行；</li>
     *   <li>迁移新增的孤儿仍然失败，校验器不会静默吞掉。</li>
     * </ul>
     */
    public record OrphanBaseline(Map<String, Long> logicalOrphans,
                                 Set<String> declaredForeignKeyViolations) {

        /** 空基线：行为与严格校验一致。 */
        public static final OrphanBaseline NONE = new OrphanBaseline(Map.of(), Set.of());

        public OrphanBaseline {
            logicalOrphans = logicalOrphans == null ? Map.of() : Map.copyOf(logicalOrphans);
            declaredForeignKeyViolations = declaredForeignKeyViolations == null
                    ? Set.of() : Set.copyOf(declaredForeignKeyViolations);
        }

        public boolean isEmpty() {
            return logicalOrphans.isEmpty() && declaredForeignKeyViolations.isEmpty();
        }
    }

    private MigrationVerifier() {
    }

    /** 以库内 PRAGMA user_version 为目标版本做完整只读复验。 */
    public static List<String> verify(Connection connection) {
        return verify(connection, readUserVersion(connection), true);
    }

    /**
     * 按指定目标版本严格校验（所有孤儿都算问题）。
     *
     * @param expectedVersion 期望的 user_version（迁移流程中即刚应用到的版本）
     * @param requireLog      是否要求 migration_log 中已有该版本的成功记录；
     *                        演练（rehearsal）尚未写日志时为 false
     */
    public static List<String> verify(Connection connection, int expectedVersion, boolean requireLog) {
        return verify(connection, expectedVersion, requireLog, OrphanBaseline.NONE);
    }

    /**
     * 按指定目标版本校验，并容忍迁移前已存在的孤儿（只报迁移新增的）。
     *
     * @param toleratedOrphans 迁移前快照上采集的孤儿基线；
     *                         {@link OrphanBaseline#NONE} 表示严格校验
     */
    public static List<String> verify(Connection connection, int expectedVersion, boolean requireLog,
                                      OrphanBaseline toleratedOrphans) {
        List<String> problems = new ArrayList<>();
        if (expectedVersion < FIRST_MIGRATION_VERSION) {
            problems.add("期望版本 v" + expectedVersion + " 低于迁移起点 v" + FIRST_MIGRATION_VERSION);
            return problems;
        }
        int current = readUserVersion(connection);
        if (current < expectedVersion) {
            problems.add("PRAGMA user_version=" + current + "，低于期望的 v" + expectedVersion);
        }
        checkSchema(connection, expectedVersion, problems);
        checkExerciseInvariants(connection, expectedVersion, problems);
        checkPhotoInvariants(connection, expectedVersion, problems);
        checkMemoryInvariants(connection, expectedVersion, problems);
        checkAdaptiveHardeningInvariants(connection, expectedVersion, problems);
        checkUuids(connection, problems);
        checkProfileReferences(connection, problems);
        checkPlanVersions(connection, problems);
        checkPlannedWorkouts(connection, problems);
        checkMigrationLog(connection, expectedVersion, requireLog, problems);
        checkDeclaredForeignKeys(connection, problems, toleratedOrphans);
        appendOrphanProblems(connection, problems, toleratedOrphans);
        return problems;
    }

    /** 校验失败时抛 {@link StorageException}；迁移流程中用于失败即回滚。 */
    public static void verifyOrThrow(Connection connection) {
        List<String> problems = verify(connection);
        if (!problems.isEmpty()) {
            throw new StorageException("数据库迁移校验未通过：" + String.join("；", problems));
        }
    }

    /** 读取 PRAGMA user_version；读取失败抛 StorageException（不能把失败当成 0）。 */
    public static int readUserVersion(Connection connection) {
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("PRAGMA user_version")) {
            return rs.next() ? rs.getInt(1) : 0;
        } catch (SQLException e) {
            throw new StorageException("读取数据库结构版本失败", e);
        }
    }

    /** 关键表 uuid 为空的行数；表/列不存在时返回 -1。 */
    public static long uuidNullCount(Connection connection, String table) {
        if (!columnExists(connection, table, "uuid")) {
            return -1L;
        }
        return count(connection, "SELECT COUNT(*) FROM " + table
                + " WHERE uuid IS NULL OR trim(uuid) = ?", "");
    }

    /** 关键表 uuid 格式非法（非 36 位标准 UUID 形状）的行数；表/列不存在时返回 -1。 */
    public static long malformedUuidCount(Connection connection, String table) {
        if (!columnExists(connection, table, "uuid")) {
            return -1L;
        }
        String sql = "SELECT COUNT(*) FROM " + table + " WHERE uuid IS NOT NULL AND ("
                + "length(uuid) <> 36 OR substr(uuid, 9, 1) <> ? OR substr(uuid, 14, 1) <> ?"
                + " OR substr(uuid, 19, 1) <> ? OR substr(uuid, 24, 1) <> ?)";
        return count(connection, sql, "-", "-", "-", "-");
    }

    /** 关键表内重复 uuid 的组数；表/列不存在时返回 -1。 */
    public static long duplicateUuidCount(Connection connection, String table) {
        if (!columnExists(connection, table, "uuid")) {
            return -1L;
        }
        return count(connection, "SELECT COUNT(*) FROM (SELECT uuid FROM " + table
                + " WHERE uuid IS NOT NULL GROUP BY uuid HAVING COUNT(*) > 1)");
    }

    /** 各关键表 uuid 为空的行数；不存在的表/列不出现在结果中。 */
    public static Map<String, Long> uuidNullCounts(Connection connection) {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String table : UUID_TABLES) {
            long count = uuidNullCount(connection, table);
            if (count >= 0) {
                counts.put(table, count);
            }
        }
        return counts;
    }

    /** 各关键表内重复 uuid 的组数；不存在的表/列不出现在结果中。 */
    public static Map<String, Long> duplicateUuidCounts(Connection connection) {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String table : UUID_TABLES) {
            long count = duplicateUuidCount(connection, table);
            if (count >= 0) {
                counts.put(table, count);
            }
        }
        return counts;
    }

    /** 各逻辑外键的孤儿行数；表不存在时跳过。 */
    public static Map<String, Long> orphanCounts(Connection connection) {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (OrphanCheck check : ORPHAN_CHECKS) {
            long count = count(connection, check.sql());
            if (count >= 0) {
                counts.put(check.description(), count);
            }
        }
        return counts;
    }

    /** 在迁移前快照上采集孤儿基线（逻辑孤儿行数 + 声明外键孤儿身份）。 */
    public static OrphanBaseline captureOrphanBaseline(Connection connection) {
        Map<String, Long> logical = new LinkedHashMap<>();
        for (Map.Entry<String, Long> entry : orphanCounts(connection).entrySet()) {
            if (entry.getValue() != null && entry.getValue() > 0) {
                logical.put(entry.getKey(), entry.getValue());
            }
        }
        return new OrphanBaseline(logical, declaredForeignKeyViolations(connection));
    }

    /** 声明外键孤儿身份集合（table/rowid/parent/fkid）；查询失败返回空集合（按严格校验处理）。 */
    static Set<String> declaredForeignKeyViolations(Connection connection) {
        Set<String> violations = new LinkedHashSet<>();
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("PRAGMA foreign_key_check")) {
            while (rs.next()) {
                violations.add(rs.getString(1) + "/" + rs.getLong(2) + "/" + rs.getString(3)
                        + "/" + rs.getInt(4));
            }
        } catch (SQLException e) {
            return Set.of();
        }
        return violations;
    }

    /** 把基线里的孤儿写成迁移告警（供 MigrationRunner 记录到 migration_log 报告）。 */
    public static List<String> toleratedOrphanWarnings(OrphanBaseline baseline) {
        if (baseline == null || baseline.isEmpty()) {
            return List.of();
        }
        List<String> warnings = new ArrayList<>();
        long logicalRows = 0L;
        List<String> descriptions = new ArrayList<>();
        for (Map.Entry<String, Long> entry : baseline.logicalOrphans().entrySet()) {
            long rows = entry.getValue() == null ? 0L : entry.getValue();
            if (rows <= 0) {
                continue;
            }
            logicalRows += rows;
            if (descriptions.size() < 3) {
                descriptions.add(entry.getKey() + " 有 " + rows + " 行");
            }
        }
        if (logicalRows > 0) {
            warnings.add("迁移前已存在 " + logicalRows + " 行逻辑孤儿数据，按原样保留："
                    + String.join("；", descriptions));
        }
        int declaredRows = baseline.declaredForeignKeyViolations().size();
        if (declaredRows > 0) {
            warnings.add("迁移前已存在 " + declaredRows + " 行声明外键孤儿数据，按原样保留");
        }
        return warnings;
    }

    /** 表是否存在。 */
    public static boolean tableExists(Connection connection, String table) {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT name FROM sqlite_master WHERE type = ? AND name = ?")) {
            statement.setString(1, "table");
            statement.setString(2, table);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            return false;
        }
    }

    /** 列是否存在（表不存在时返回 false）。 */
    public static boolean columnExists(Connection connection, String table, String column) {
        if (!tableExists(connection, table)) {
            return false;
        }
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (rs.next()) {
                if (column.equalsIgnoreCase(rs.getString("name"))) {
                    return true;
                }
            }
        } catch (SQLException e) {
            return false;
        }
        return false;
    }

    /** 索引是否存在。 */
    public static boolean indexExists(Connection connection, String index) {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT name FROM sqlite_master WHERE type = ? AND name = ?")) {
            statement.setString(1, "index");
            statement.setString(2, index);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            return false;
        }
    }

    /** 无参数计数查询；失败返回 -1（由调用方区分“不存在”与 0）。 */
    static long count(Connection connection, String sql) {
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : 0L;
        } catch (SQLException e) {
            return -1L;
        }
    }

    /** 带字符串参数的计数查询；失败返回 -1。 */
    static long count(Connection connection, String sql, String... parameters) {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) {
                statement.setString(i + 1, parameters[i]);
            }
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        } catch (SQLException e) {
            return -1L;
        }
    }

    private static void checkSchema(Connection connection, int expectedVersion, List<String> problems) {
        for (String table : V8_TABLES) {
            if (!tableExists(connection, table)) {
                problems.add("缺少 v8 表：" + table);
            }
        }
        for (String[] required : REQUIRED_COLUMNS) {
            if (!columnExists(connection, required[0], required[1])) {
                problems.add("缺少 v8 列：" + required[0] + "." + required[1]);
            }
        }
        for (String index : REQUIRED_INDEXES) {
            if (!indexExists(connection, index)) {
                problems.add("缺少 v8 索引：" + index);
            }
        }
        if (expectedVersion >= 9) {
            checkExerciseSchema(connection, problems);
        }
        if (expectedVersion >= 10) {
            checkPhotoSchema(connection, problems);
        }
        if (expectedVersion >= 11) {
            checkMemorySchema(connection, problems);
        }
        if (expectedVersion >= 12) {
            checkSyncReceiptSchema(connection, problems);
        }
        if (expectedVersion >= 13) {
            checkAdaptiveSchema(connection, problems);
        }
        if (expectedVersion >= 14) {
            for (String[] required : V14_REQUIRED_COLUMNS) {
                if (!columnExists(connection, required[0], required[1])) {
                    problems.add("缺少 v14 列：" + required[0] + "." + required[1]);
                }
            }
        }
        if (expectedVersion >= 15) {
            checkAdaptiveHardeningSchema(connection, problems);
        }
        if (expectedVersion >= 16) {
            for (String[] required : V16_REQUIRED_COLUMNS) {
                if (!columnExists(connection, required[0], required[1])) {
                    problems.add("缺少 v16 列：" + required[0] + "." + required[1]);
                }
            }
        }
        if (expectedVersion >= 17) {
            for (String[] required : V17_REQUIRED_COLUMNS) {
                if (!columnExists(connection, required[0], required[1])) {
                    problems.add("缺少 v17 列：" + required[0] + "." + required[1]);
                }
            }
        }
        if (expectedVersion >= 18) {
            for (String[] required : V18_REQUIRED_COLUMNS) {
                if (!columnExists(connection, required[0], required[1])) {
                    problems.add("缺少 v18 列：" + required[0] + "." + required[1]);
                }
            }
        }
        if (expectedVersion >= 19) {
            for (String[] required : V19_REQUIRED_COLUMNS) {
                if (!columnExists(connection, required[0], required[1])) {
                    problems.add("缺少 v19 列/表：" + required[0] + "." + required[1]);
                }
            }
        }
        if (expectedVersion >= 20) {
            for (String[] required : V20_REQUIRED_COLUMNS) {
                if (!columnExists(connection, required[0], required[1])) {
                    problems.add("缺少 v20 列：" + required[0] + "." + required[1]);
                }
            }
        }
    }

    /** v15 自适应硬化 schema：任务表/新增列/索引。 */
    private static void checkAdaptiveHardeningSchema(Connection connection, List<String> problems) {
        for (String table : V15_TABLES) {
            if (!tableExists(connection, table)) {
                problems.add("缺少 v15 表：" + table);
            }
        }
        for (String[] required : V15_REQUIRED_COLUMNS) {
            if (!columnExists(connection, required[0], required[1])) {
                problems.add("缺少 v15 列：" + required[0] + "." + required[1]);
            }
        }
        for (String index : V15_REQUIRED_INDEXES) {
            if (!indexExists(connection, index)) {
                problems.add("缺少 v15 索引：" + index);
            }
        }
    }

    /** v13 自适应闭环 schema。 */
    private static void checkAdaptiveSchema(Connection connection, List<String> problems) {
        for (String table : V13_TABLES) {
            if (!tableExists(connection, table)) {
                problems.add("缺少 v13 表：" + table);
            }
        }
        for (String[] required : V13_REQUIRED_COLUMNS) {
            if (!columnExists(connection, required[0], required[1])) {
                problems.add("缺少 v13 列：" + required[0] + "." + required[1]);
            }
        }
        for (String index : V13_REQUIRED_INDEXES) {
            if (!indexExists(connection, index)) {
                problems.add("缺少 v13 索引：" + index);
            }
        }
    }

    /** v15 自适应硬化不变量：旧结果状态已归一、目标版本有效、任务状态合法。 */
    private static void checkAdaptiveHardeningInvariants(Connection connection, int expectedVersion,
                                                         List<String> problems) {
        if (expectedVersion < 15 || !tableExists(connection, V13AdaptiveMigration.OUTCOME_TABLE)) {
            return;
        }
        long legacyStatus = count(connection, "SELECT COUNT(*) FROM outcome_evaluation"
                + " WHERE status IN ('PENDING','COMPLETE')");
        if (legacyStatus > 0) {
            problems.add("outcome_evaluation 仍有 " + legacyStatus + " 行旧状态（PENDING/COMPLETE），"
                    + "v15 迁移未完成状态归一");
        }
        long badGoalVersion = count(connection, "SELECT COUNT(*) FROM adaptive_goal"
                + " WHERE goal_version IS NULL OR goal_version < 1");
        if (badGoalVersion > 0) {
            problems.add("adaptive_goal 有 " + badGoalVersion + " 行 goal_version 无效");
        }
        if (tableExists(connection, V15AdaptiveHardeningMigration.TASK_RUN_TABLE)) {
            long badTaskStatus = count(connection, "SELECT COUNT(*) FROM adaptive_task_run"
                    + " WHERE status NOT IN ('RUNNING','SUCCESS','FAILED','CANCELED')");
            if (badTaskStatus > 0) {
                problems.add("adaptive_task_run 有 " + badTaskStatus + " 行状态非法");
            }
        }
    }

    /** v12 同步收据 schema：表/列/索引；只在期望版本 >= 12 时检查。 */
    private static void checkSyncReceiptSchema(Connection connection, List<String> problems) {
        for (String table : V12_TABLES) {
            if (!tableExists(connection, table)) {
                problems.add("缺少 v12 表：" + table);
            }
        }
        for (String[] required : V12_REQUIRED_COLUMNS) {
            if (!columnExists(connection, required[0], required[1])) {
                problems.add("缺少 v12 列：" + required[0] + "." + required[1]);
            }
        }
        for (String index : V12_REQUIRED_INDEXES) {
            if (!indexExists(connection, index)) {
                problems.add("缺少 v12 索引：" + index);
            }
        }
    }

    /** v11 Agent 记忆 schema（表/列/索引）；只在期望版本 >= 11 时检查，避免 v10 演练误报。 */
    private static void checkMemorySchema(Connection connection, List<String> problems) {
        for (String table : V11_TABLES) {
            if (!tableExists(connection, table)) {
                problems.add("缺少 v11 表：" + table);
            }
        }
        for (String[] required : V11_REQUIRED_COLUMNS) {
            if (!columnExists(connection, required[0], required[1])) {
                problems.add("缺少 v11 列：" + required[0] + "." + required[1]);
            }
        }
        for (String index : V11_REQUIRED_INDEXES) {
            if (!indexExists(connection, index)) {
                problems.add("缺少 v11 索引：" + index);
            }
        }
    }

    /**
     * v11 Agent 记忆不变量：身份与内容非空、revision >= 1。
     *
     * <p>迁移刚建表时是空表，检查自然通过；应用写入后的独立复验能发现损坏行。
     * 软删除行仍保留身份字段，因此同样参与检查。</p>
     */
    private static void checkMemoryInvariants(Connection connection, int expectedVersion,
                                              List<String> problems) {
        if (expectedVersion < 11
                || !tableExists(connection, V11AgentMemoryMigration.TABLE)) {
            return;
        }
        long badId = count(connection, "SELECT COUNT(*) FROM agent_memory"
                + " WHERE id IS NULL OR trim(id) = ''");
        if (badId > 0) {
            problems.add("agent_memory 有 " + badId + " 行 id 为空");
        }
        long badProfile = count(connection, "SELECT COUNT(*) FROM agent_memory"
                + " WHERE profile_id IS NULL OR trim(profile_id) = ''");
        if (badProfile > 0) {
            problems.add("agent_memory 有 " + badProfile + " 行 profile_id 为空");
        }
        long badIdentity = count(connection, "SELECT COUNT(*) FROM agent_memory"
                + " WHERE category IS NULL OR trim(category) = ''"
                + " OR memory_key IS NULL OR trim(memory_key) = ''");
        if (badIdentity > 0) {
            problems.add("agent_memory 有 " + badIdentity + " 行 category/memory_key 为空");
        }
        long badValue = count(connection, "SELECT COUNT(*) FROM agent_memory"
                + " WHERE value IS NULL OR confidence IS NULL OR trim(confidence) = ''");
        if (badValue > 0) {
            problems.add("agent_memory 有 " + badValue + " 行 value/confidence 为空");
        }
        long badTimestamps = count(connection, "SELECT COUNT(*) FROM agent_memory"
                + " WHERE created_at IS NULL OR trim(created_at) = ''"
                + " OR updated_at IS NULL OR trim(updated_at) = ''");
        if (badTimestamps > 0) {
            problems.add("agent_memory 有 " + badTimestamps + " 行时间戳为空");
        }
        long badRevision = count(connection, "SELECT COUNT(*) FROM agent_memory WHERE revision < 1");
        if (badRevision > 0) {
            problems.add("agent_memory 有 " + badRevision + " 行 revision < 1");
        }
    }

    /** v10 照片索引 schema（表/列/索引）；只在期望版本 >= 10 时检查，避免 v9 演练误报。 */
    private static void checkPhotoSchema(Connection connection, List<String> problems) {
        for (String table : V10_TABLES) {
            if (!tableExists(connection, table)) {
                problems.add("缺少 v10 表：" + table);
            }
        }
        for (String[] required : V10_REQUIRED_COLUMNS) {
            if (!columnExists(connection, required[0], required[1])) {
                problems.add("缺少 v10 列：" + required[0] + "." + required[1]);
            }
        }
        for (String index : V10_REQUIRED_INDEXES) {
            if (!indexExists(connection, index)) {
                problems.add("缺少 v10 索引：" + index);
            }
        }
    }

    /**
     * v10 照片索引不变量：uuid/加密路径/日期/视角/创建时间非空，视角取值合法，uuid 唯一。
     *
     * <p>迁移刚建表时是空表，检查自然通过；应用写入后的独立复验能发现损坏行。</p>
     */
    private static void checkPhotoInvariants(Connection connection, int expectedVersion,
                                             List<String> problems) {
        if (expectedVersion < 10 || !tableExists(connection, "progress_photo")) {
            return;
        }
        long badUuid = count(connection, "SELECT COUNT(*) FROM progress_photo"
                + " WHERE uuid IS NULL OR trim(uuid) = ''");
        if (badUuid > 0) {
            problems.add("progress_photo 有 " + badUuid + " 行 uuid 为空");
        }
        long malformedUuid = malformedUuidCount(connection, "progress_photo");
        if (malformedUuid > 0) {
            problems.add("progress_photo 有 " + malformedUuid + " 行 uuid 格式非法");
        }
        long duplicateUuid = duplicateUuidCount(connection, "progress_photo");
        if (duplicateUuid > 0) {
            problems.add("progress_photo 有 " + duplicateUuid + " 组重复 uuid");
        }
        long badDate = count(connection, "SELECT COUNT(*) FROM progress_photo"
                + " WHERE photo_date IS NULL OR trim(photo_date) = ''");
        if (badDate > 0) {
            problems.add("progress_photo 有 " + badDate + " 行 photo_date 为空");
        }
        long badView = count(connection, "SELECT COUNT(*) FROM progress_photo"
                + " WHERE \"view\" IS NULL OR trim(\"view\") = ''"
                + " OR \"view\" NOT IN ('FRONT','SIDE','BACK','OTHER')");
        if (badView > 0) {
            problems.add("progress_photo 有 " + badView + " 行 view 缺失或非法");
        }
        long badPath = count(connection, "SELECT COUNT(*) FROM progress_photo"
                + " WHERE encrypted_path IS NULL OR trim(encrypted_path) = ''");
        if (badPath > 0) {
            problems.add("progress_photo 有 " + badPath + " 行 encrypted_path 为空");
        }
        long badCreated = count(connection, "SELECT COUNT(*) FROM progress_photo"
                + " WHERE created_at IS NULL OR trim(created_at) = ''");
        if (badCreated > 0) {
            problems.add("progress_photo 有 " + badCreated + " 行 created_at 为空");
        }
    }

    /** v9 动作库 schema（表/列/索引）；只在期望版本 >= 9 时检查，避免 v8 演练误报。 */
    private static void checkExerciseSchema(Connection connection, List<String> problems) {
        for (String table : V9_TABLES) {
            if (!tableExists(connection, table)) {
                problems.add("缺少 v9 表：" + table);
            }
        }
        for (String[] required : V9_REQUIRED_COLUMNS) {
            if (!columnExists(connection, required[0], required[1])) {
                problems.add("缺少 v9 列：" + required[0] + "." + required[1]);
            }
        }
        for (String index : V9_REQUIRED_INDEXES) {
            if (!indexExists(connection, index)) {
                problems.add("缺少 v9 索引：" + index);
            }
        }
    }

    /**
     * v9 动作库不变量：内置动作/别名/肌群/映射的合法性与未映射原因。
     *
     * <p>只在期望版本 >= 9 时检查：旧库/降级重跑场景可能在 user_version=8 阶段就已存在 v9 表，
     * 但此时 v9 尚未执行，未映射行是合法中间态，不能误报。</p>
     */
    private static void checkExerciseInvariants(Connection connection, int expectedVersion,
                                                List<String> problems) {
        if (expectedVersion < 9 || !tableExists(connection, "exercise")) {
            return;
        }
        long builtin = count(connection, "SELECT COUNT(*) FROM exercise WHERE source = ?",
                "BUILTIN");
        if (builtin <= 0) {
            problems.add("exercise 表没有 BUILTIN 内置动作");
        }
        long duplicateNames = count(connection, "SELECT COUNT(*) FROM (SELECT name_zh FROM exercise"
                + " WHERE source = 'BUILTIN' GROUP BY name_zh HAVING COUNT(*) > 1)");
        if (duplicateNames > 0) {
            problems.add("exercise 有 " + duplicateNames + " 组重复内置中文名");
        }
        long badFlags = count(connection, "SELECT COUNT(*) FROM exercise"
                + " WHERE custom_flag NOT IN (0, 1) OR active NOT IN (0, 1)");
        if (badFlags > 0) {
            problems.add("exercise 有 " + badFlags + " 行 custom_flag/active 非 0/1");
        }
        long badTracking = count(connection, "SELECT COUNT(*) FROM exercise WHERE tracking_type IS NULL"
                + " OR tracking_type NOT IN ('WEIGHT_REPS','BODYWEIGHT_REPS','ASSISTED_REPS',"
                + " 'DURATION','DISTANCE_TIME','ISOMETRIC','CUSTOM')");
        if (badTracking > 0) {
            problems.add("exercise 有 " + badTracking + " 行非法 tracking_type");
        }
        long badRole = count(connection, "SELECT COUNT(*) FROM exercise_muscle"
                + " WHERE role NOT IN ('PRIMARY','SECONDARY')");
        if (badRole > 0) {
            problems.add("exercise_muscle 有 " + badRole + " 行非法 role");
        }
        long badGuide = count(connection, "SELECT COUNT(*) FROM exercise_guide"
                + " WHERE match_type IN ('EXACT','REUSED')"
                + " AND (guide_key IS NULL OR trim(guide_key) = '')");
        if (badGuide > 0) {
            problems.add("exercise_guide 有 " + badGuide + " 行已映射教学缺少 guide_key");
        }
        if (columnExists(connection, "plan_exercise", "exercise_id")) {
            long unmapped = count(connection, "SELECT COUNT(*) FROM plan_exercise"
                    + " WHERE exercise_id IS NULL AND name IS NOT NULL AND trim(name) <> ''");
            if (unmapped > 0) {
                problems.add("plan_exercise 有 " + unmapped + " 行非空名称未映射 exercise_id");
            }
        }
        if (columnExists(connection, "training_record", "exercise_id")) {
            long unmapped = count(connection, "SELECT COUNT(*) FROM training_record"
                    + " WHERE exercise_id IS NULL AND exercise_name IS NOT NULL"
                    + " AND trim(exercise_name) <> ''");
            if (unmapped > 0) {
                problems.add("training_record 有 " + unmapped + " 行非空名称未映射 exercise_id");
            }
        }
    }

    private static void checkUuids(Connection connection, List<String> problems) {
        for (String table : UUID_TABLES) {
            long nulls = uuidNullCount(connection, table);
            if (nulls > 0) {
                problems.add("表 " + table + " 有 " + nulls + " 行 uuid 为空");
            }
            long malformed = malformedUuidCount(connection, table);
            if (malformed > 0) {
                problems.add("表 " + table + " 有 " + malformed + " 行 uuid 格式非法");
            }
            long duplicates = duplicateUuidCount(connection, table);
            if (duplicates > 0) {
                problems.add("表 " + table + " 有 " + duplicates + " 组重复 uuid");
            }
        }
    }

    private static void checkProfileReferences(Connection connection, List<String> problems) {
        if (!tableExists(connection, "profile")) {
            return;
        }
        long defaultProfile = count(connection, "SELECT COUNT(*) FROM profile WHERE id = ?",
                DEFAULT_PROFILE_ID);
        if (defaultProfile <= 0) {
            problems.add("缺少默认档案 profile.id=" + DEFAULT_PROFILE_ID);
        }
        for (String table : PROFILE_TABLES) {
            if (!columnExists(connection, table, "profile_id")) {
                continue;
            }
            long nulls = count(connection, "SELECT COUNT(*) FROM " + table
                    + " WHERE profile_id IS NULL OR trim(profile_id) = ?", "");
            if (nulls > 0) {
                problems.add("表 " + table + " 有 " + nulls + " 行 profile_id 为空");
            }
            long orphans = count(connection, "SELECT COUNT(*) FROM " + table
                    + " WHERE profile_id IS NOT NULL AND profile_id NOT IN (SELECT id FROM profile)");
            if (orphans > 0) {
                problems.add("表 " + table + " 有 " + orphans + " 行 profile_id 指向不存在的档案");
            }
        }
    }

    private static void checkPlanVersions(Connection connection, List<String> problems) {
        if (!tableExists(connection, "plan_version")) {
            return;
        }
        long badRows = count(connection, "SELECT COUNT(*) FROM plan_version WHERE plan_uuid IS NULL"
                + " OR trim(plan_uuid) = ? OR plan_id IS NULL OR version < 1", "");
        if (badRows > 0) {
            problems.add("plan_version 有 " + badRows + " 行缺少 plan_uuid/plan_id 或 version < 1");
        }
        long emptySnapshots = count(connection, "SELECT COUNT(*) FROM plan_version"
                + " WHERE snapshot_json IS NULL OR trim(snapshot_json) = ?", "");
        if (emptySnapshots > 0) {
            problems.add("plan_version 有 " + emptySnapshots + " 行快照为空");
        }
        long mismatchedIds = count(connection, "SELECT COUNT(*) FROM plan_version v"
                + " JOIN training_plan p ON p.uuid = v.plan_uuid WHERE v.plan_id <> p.id");
        if (mismatchedIds > 0) {
            problems.add("plan_version 有 " + mismatchedIds + " 行 plan_id 与 plan_uuid 不一致");
        }
        long missingFirstVersion = count(connection,
                "SELECT COUNT(*) FROM (SELECT DISTINCT plan_uuid FROM plan_version"
                        + " WHERE plan_uuid IS NOT NULL) x WHERE NOT EXISTS (SELECT 1 FROM plan_version v"
                        + " WHERE v.plan_uuid = x.plan_uuid AND v.version = 1)");
        if (missingFirstVersion > 0) {
            problems.add("plan_version 有 " + missingFirstVersion + " 个计划缺少 v1 快照");
        }
    }

    private static void checkPlannedWorkouts(Connection connection, List<String> problems) {
        if (!tableExists(connection, "planned_workout")) {
            return;
        }
        long nullState = count(connection, "SELECT COUNT(*) FROM planned_workout"
                + " WHERE state IS NULL OR trim(state) = ?", "");
        if (nullState > 0) {
            problems.add("planned_workout 有 " + nullState + " 行 state 为空");
        }
        long badRevision = count(connection, "SELECT COUNT(*) FROM planned_workout WHERE revision < 1");
        if (badRevision > 0) {
            problems.add("planned_workout 有 " + badRevision + " 行 revision < 1");
        }
    }

    private static void checkMigrationLog(Connection connection, int expectedVersion, boolean requireLog,
                                          List<String> problems) {
        if (!tableExists(connection, "migration_log")) {
            return;
        }
        for (int version = FIRST_MIGRATION_VERSION; version <= expectedVersion; version++) {
            if (!requireLog && version == expectedVersion) {
                continue;
            }
            long success = count(connection, "SELECT COUNT(*) FROM migration_log WHERE version = ?"
                    + " AND status = ?", String.valueOf(version), "SUCCESS");
            if (success < 1) {
                problems.add("migration_log 缺少 v" + version + " 的成功记录");
            }
        }
    }

    private static void checkDeclaredForeignKeys(Connection connection, List<String> problems,
                                                 OrphanBaseline toleratedOrphans) {
        Set<String> tolerated = toleratedOrphans == null
                ? Set.of() : toleratedOrphans.declaredForeignKeyViolations();
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("PRAGMA foreign_key_check")) {
            List<String> examples = new ArrayList<>();
            long count = 0;
            while (rs.next()) {
                String identity = rs.getString(1) + "/" + rs.getLong(2) + "/" + rs.getString(3)
                        + "/" + rs.getInt(4);
                if (tolerated.contains(identity)) {
                    continue;
                }
                count++;
                if (examples.size() < 5) {
                    examples.add(rs.getString(1) + " -> " + rs.getString(3));
                }
            }
            if (count > 0) {
                problems.add("声明外键存在 " + count + " 行孤儿（示例：" + String.join("，", examples) + "）");
            }
        } catch (SQLException e) {
            problems.add("执行 PRAGMA foreign_key_check 失败：" + e.getMessage());
        }
    }

    private static void appendOrphanProblems(Connection connection, List<String> problems,
                                             OrphanBaseline toleratedOrphans) {
        Map<String, Long> tolerated = toleratedOrphans == null
                ? Map.of() : toleratedOrphans.logicalOrphans();
        for (Map.Entry<String, Long> entry : orphanCounts(connection).entrySet()) {
            long count = entry.getValue();
            if (count <= 0) {
                continue;
            }
            long allowed = tolerated.getOrDefault(entry.getKey(), 0L);
            if (count > allowed) {
                if (allowed == 0L) {
                    problems.add("孤儿数据：" + entry.getKey() + " 有 " + count + " 行");
                } else {
                    problems.add("孤儿数据：" + entry.getKey() + " 有 " + count + " 行（其中新增 "
                            + (count - allowed) + " 行）");
                }
            }
        }
    }
}
