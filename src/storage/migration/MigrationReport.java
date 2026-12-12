package storage.migration;

import java.nio.file.Path;
import java.sql.Connection;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 单个版本的迁移报告：迁移前后行数、uuid 回填结果、计划版本快照数、孤儿/重复检查、
 * 文件式存储核验结果与告警。
 *
 * <p>报告以 JSON 写入 {@code migration_log.report_json}，可用 {@code util.SimpleJson} 解析；
 * 只记录事实，缺失/未知不被伪造成 0。</p>
 */
public final class MigrationReport {

    /** 迁移前后做行数对比的表（覆盖 v1–v7 业务表与 v8 新表）。 */
    private static final List<String> TRACKED_TABLES = List.of(
            "training_plan", "training_session", "training_record", "training_set",
            "body_data", "diet_entry", "diet_favorite", "deleted_item",
            "planned_workout", "planned_workout_exercise", "template", "template_exercise",
            "weekly_plan", "ai_conversation", "ai_message", "plan_exercise", "plan_set",
            "diet_plan", "workout_session_draft", "profile", "plan_version", "cycle",
            "recommendation", "action_proposal", "audit_event", "migration_log",
            "exercise", "exercise_alias", "exercise_muscle", "exercise_alternative",
            "exercise_guide", "progress_photo", "adaptive_goal", "personal_baseline",
            "decision_event", "outcome_evaluation", "adaptive_policy", "analysis_dataset_snapshot");

    /** 迁移前快照（行数 + 关键表 uuid 为空的行数）。 */
    static final class Capture {
        private final Map<String, Long> tableRows;
        private final Map<String, Long> uuidNulls;

        private Capture(Map<String, Long> tableRows, Map<String, Long> uuidNulls) {
            this.tableRows = tableRows;
            this.uuidNulls = uuidNulls;
        }
    }

    private final int fromVersion;
    private final int toVersion;
    private final String migrationName;
    private final String appliedAt;
    private final String backupFile;
    private final Map<String, Long> tableRowsBefore;
    private final Map<String, Long> tableRowsAfter;
    private final Map<String, Long> uuidNullsBefore;
    private final Map<String, Long> uuidNullsAfter;
    private final long planVersionSnapshots;
    private final long planVersionRows;
    private final long profileRows;
    private final long orphanRowCount;
    private final long duplicateUuidRowCount;
    private final long malformedUuidRowCount;
    private final LegacyFileStoreCheck fileStore;
    private final Map<String, Long> details;
    private final List<String> warnings;

    private MigrationReport(int fromVersion, int toVersion, String migrationName, String appliedAt,
                            String backupFile, Map<String, Long> tableRowsBefore,
                            Map<String, Long> tableRowsAfter, Map<String, Long> uuidNullsBefore,
                            Map<String, Long> uuidNullsAfter, long planVersionSnapshots,
                            long planVersionRows, long profileRows, long orphanRowCount,
                            long duplicateUuidRowCount, long malformedUuidRowCount,
                            LegacyFileStoreCheck fileStore, Map<String, Long> details,
                            List<String> warnings) {
        this.fromVersion = fromVersion;
        this.toVersion = toVersion;
        this.migrationName = migrationName;
        this.appliedAt = appliedAt;
        this.backupFile = backupFile;
        this.tableRowsBefore = Collections.unmodifiableMap(new LinkedHashMap<>(tableRowsBefore));
        this.tableRowsAfter = Collections.unmodifiableMap(new LinkedHashMap<>(tableRowsAfter));
        this.uuidNullsBefore = Collections.unmodifiableMap(new LinkedHashMap<>(uuidNullsBefore));
        this.uuidNullsAfter = Collections.unmodifiableMap(new LinkedHashMap<>(uuidNullsAfter));
        this.planVersionSnapshots = planVersionSnapshots;
        this.planVersionRows = planVersionRows;
        this.profileRows = profileRows;
        this.orphanRowCount = orphanRowCount;
        this.duplicateUuidRowCount = duplicateUuidRowCount;
        this.malformedUuidRowCount = malformedUuidRowCount;
        this.fileStore = fileStore;
        this.details = Collections.unmodifiableMap(new LinkedHashMap<>(details));
        this.warnings = Collections.unmodifiableList(new ArrayList<>(warnings));
    }

    /** 迁移开始前采集快照（只读查询）。 */
    static Capture capture(Connection connection) {
        Map<String, Long> tableRows = new LinkedHashMap<>();
        for (String table : TRACKED_TABLES) {
            if (!MigrationVerifier.tableExists(connection, table)) {
                continue;
            }
            long rows = MigrationVerifier.count(connection, "SELECT COUNT(*) FROM " + table);
            if (rows >= 0) {
                tableRows.put(table, rows);
            }
        }
        return new Capture(tableRows, MigrationVerifier.uuidNullCounts(connection));
    }

    /** 迁移完成后生成报告（在真实库事务内调用，只读查询）。 */
    static MigrationReport finish(Capture before, Connection connection, int fromVersion, int toVersion,
                                  String migrationName, Path backupFile, Map<String, Long> details,
                                  List<String> extraWarnings) {
        Map<String, Long> tableRowsAfter = new LinkedHashMap<>();
        for (String table : TRACKED_TABLES) {
            if (!MigrationVerifier.tableExists(connection, table)) {
                continue;
            }
            long rows = MigrationVerifier.count(connection, "SELECT COUNT(*) FROM " + table);
            if (rows >= 0) {
                tableRowsAfter.put(table, rows);
            }
        }
        Map<String, Long> uuidNullsAfter = MigrationVerifier.uuidNullCounts(connection);
        long planVersionRows = Math.max(0L,
                MigrationVerifier.count(connection, "SELECT COUNT(*) FROM plan_version"));
        long planVersionSnapshots = Math.max(0L, MigrationVerifier.count(connection,
                "SELECT COUNT(*) FROM plan_version WHERE reason = ?",
                V8DomainMigration.LEGACY_SNAPSHOT_REASON));
        long profileRows = Math.max(0L,
                MigrationVerifier.count(connection, "SELECT COUNT(*) FROM profile"));
        long orphanRows = sum(MigrationVerifier.orphanCounts(connection));
        long duplicateUuidRows = sum(MigrationVerifier.duplicateUuidCounts(connection));
        long malformedUuidRows = 0L;
        for (String table : MigrationVerifier.UUID_TABLES) {
            long malformed = MigrationVerifier.malformedUuidCount(connection, table);
            if (malformed > 0) {
                malformedUuidRows += malformed;
            }
        }
        LegacyFileStoreCheck fileStore = LegacyFileStoreCheck.capture(connection);
        List<String> warnings = new ArrayList<>();
        if (extraWarnings != null) {
            for (String warning : extraWarnings) {
                if (warning != null && !warning.isBlank()) {
                    warnings.add(warning);
                }
            }
        }
        for (Map.Entry<String, Long> entry : uuidNullsAfter.entrySet()) {
            if (entry.getValue() > 0) {
                warnings.add("迁移后仍有 " + entry.getValue() + " 行 uuid 为空：" + entry.getKey());
            }
        }
        if (duplicateUuidRows > 0) {
            warnings.add("迁移后存在 " + duplicateUuidRows + " 组重复 uuid");
        }
        if (malformedUuidRows > 0) {
            warnings.add("迁移后存在 " + malformedUuidRows + " 行非法 uuid");
        }
        if (orphanRows > 0) {
            warnings.add("迁移后存在 " + orphanRows + " 行孤儿数据");
        }
        String fileStoreWarning = fileStore.warning();
        if (fileStoreWarning != null) {
            warnings.add(fileStoreWarning);
        }
        Map<String, Long> reportDetails = details == null ? Map.of() : details;
        return new MigrationReport(fromVersion, toVersion, migrationName, Instant.now().toString(),
                backupFile == null ? null : backupFile.toString(), before.tableRows, tableRowsAfter,
                before.uuidNulls, uuidNullsAfter, planVersionSnapshots, planVersionRows, profileRows,
                orphanRows, duplicateUuidRows, malformedUuidRows, fileStore, reportDetails, warnings);
    }

    public int fromVersion() {
        return fromVersion;
    }

    public int toVersion() {
        return toVersion;
    }

    public String migrationName() {
        return migrationName;
    }

    public String appliedAt() {
        return appliedAt;
    }

    public String backupFile() {
        return backupFile;
    }

    public Map<String, Long> tableRowsBefore() {
        return tableRowsBefore;
    }

    public Map<String, Long> tableRowsAfter() {
        return tableRowsAfter;
    }

    public Map<String, Long> uuidNullsBefore() {
        return uuidNullsBefore;
    }

    public Map<String, Long> uuidNullsAfter() {
        return uuidNullsAfter;
    }

    public long planVersionSnapshotCount() {
        return planVersionSnapshots;
    }

    public long planVersionRowCount() {
        return planVersionRows;
    }

    public long profileRowCount() {
        return profileRows;
    }

    public long orphanRowCount() {
        return orphanRowCount;
    }

    public long duplicateUuidRowCount() {
        return duplicateUuidRowCount;
    }

    public long malformedUuidRowCount() {
        return malformedUuidRowCount;
    }

    /** 本版本特有的报告计数（v9 动作库映射等）；无则为空。 */
    public Map<String, Long> details() {
        return details;
    }

    public List<String> warnings() {
        return warnings;
    }

    /** 报告 JSON（写入 migration_log.report_json）。 */
    public String toJson() {
        JsonWriter json = new JsonWriter();
        json.beginObject();
        json.name("fromVersion").value(fromVersion);
        json.name("toVersion").value(toVersion);
        json.name("migration").value(migrationName);
        json.name("appliedAt").value(appliedAt);
        json.name("backup").value(backupFile);
        writeMap(json, "tableRowsBefore", tableRowsBefore);
        writeMap(json, "tableRowsAfter", tableRowsAfter);
        writeMap(json, "uuidNullsBefore", uuidNullsBefore);
        writeMap(json, "uuidNullsAfter", uuidNullsAfter);
        json.name("planVersionSnapshots").value(planVersionSnapshots);
        json.name("planVersionRows").value(planVersionRows);
        json.name("profileRows").value(profileRows);
        json.name("orphanRows").value(orphanRowCount);
        json.name("duplicateUuidRows").value(duplicateUuidRowCount);
        json.name("malformedUuidRows").value(malformedUuidRowCount);
        json.name("fileStore");
        fileStore.writeJson(json);
        writeMap(json, "details", details);
        json.name("warnings").beginArray();
        for (String warning : warnings) {
            json.value(warning);
        }
        json.endArray();
        json.endObject();
        return json.finish();
    }

    /** 一行摘要，供启动日志使用。 */
    public String summary() {
        return "v" + fromVersion + " -> v" + toVersion + " " + migrationName
                + "（计划快照 " + planVersionSnapshots + "，档案 " + profileRows
                + "，孤儿 " + orphanRowCount + "）";
    }

    private static void writeMap(JsonWriter json, String name, Map<String, Long> values) {
        json.name(name).beginObject();
        for (Map.Entry<String, Long> entry : values.entrySet()) {
            json.name(entry.getKey()).value(entry.getValue().longValue());
        }
        json.endObject();
    }

    private static long sum(Map<String, Long> counts) {
        long total = 0L;
        for (Long value : counts.values()) {
            if (value != null && value > 0) {
                total += value;
            }
        }
        return total;
    }
}
