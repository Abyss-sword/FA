package storage.migration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import domain.exercise.BuiltinExerciseSeed;
import domain.exercise.BuiltinExerciseSeed.SeedExercise;
import domain.exercise.CommonExercises;
import domain.exercise.ExerciseAlias;
import domain.exercise.ExerciseIds;
import domain.exercise.ExerciseMatcher;
import domain.exercise.ExerciseRecord;
import domain.exercise.ExerciseResolution;
import domain.exercise.ExerciseSource;
import domain.exercise.ExerciseTeaching;
import domain.exercise.GuideMatchType;
import domain.exercise.MatchConfidence;
import domain.exercise.MovementPattern;
import domain.exercise.MuscleAttribution;
import intelligence.TrackingType;
import model.MuscleGroup;

/**
 * v9 动作库迁移（M2 EX-01）：稳定 exerciseId、双语/别名、追踪类型、多对多肌群、
 * 替代动作、教学映射，并把历史 plan_exercise / training_record 名称回填为 exercise_id。
 *
 * <p>迁移内容：</p>
 * <ol>
 *   <li>建表 {@code exercise / exercise_alias / exercise_muscle / exercise_alternative /
 *       exercise_guide} 与索引；</li>
 *   <li>从 {@link BuiltinExerciseSeed}（ExerciseCatalog 1154 条 + ExerciseGuideLibrary）
 *       写入内置动作；未知字段保持 NULL（英文名只补常用 100，许可未知为 NULL）；</li>
 *   <li>按主肌群 + 动作模式 + 器械/追踪类型生成替代候选（规则生成，reason 注明启发式）；</li>
 *   <li>给 plan_exercise / training_record 增加 exercise_id 并用名称匹配回填；
 *       未知名称写入 USER/custom 确定性动作后回填，旧 name 列保留用于展示/回退；</li>
 *   <li>迁移报告记录 H/M/L/UNKNOWN 计数、未映射/待补教学等事实，并做自检，
 *       任何关键不变量不满足都会抛异常让整个迁移回滚。</li>
 * </ol>
 *
 * <p>幂等：表/索引 IF NOT EXISTS；种子/别名/肌群/教学/替代 INSERT OR IGNORE；
 * 回填只处理 exercise_id 为 NULL 的行。未知值不伪造（缺英文名/许可/器械保持 NULL）。</p>
 */
public final class V9ExerciseMigration implements Migration, MigrationDetails {

    /** 迁移版本号。 */
    public static final int VERSION = 9;
    /** 迁移名称（写入 migration_log）。 */
    public static final String NAME = "v9-exercise";

    /** 历史未知动作的默认追踪类型（未知动作不强行套用重量×次数口径）。 */
    private static final String CUSTOM_TRACKING = TrackingType.CUSTOM.name();

    /** 单个动作替代候选上限。 */
    private static final int MAX_ALTERNATIVES = 5;

    /** 最近一次 apply 的映射统计（供 migration_log 报告；同一实例先演练后真实库）。 */
    private volatile MappingSummary lastSummary = MappingSummary.EMPTY;

    @Override
    public int version() {
        return VERSION;
    }

    @Override
    public String name() {
        return NAME;
    }

    @Override
    public void apply(Connection connection) throws SQLException {
        ensureColumns(connection);
        ensureTables(connection);
        createIndexes(connection);
        List<SeedExercise> seeds = loadSeeds();
        seedBuiltins(connection, seeds);
        seedAlternatives(connection);
        lastSummary = backfillHistory(connection);
        List<String> problems = verify(connection, seeds.size());
        if (!problems.isEmpty()) {
            throw new SQLException("v9 动作库自检未通过：" + String.join("；", problems));
        }
    }

    private static List<SeedExercise> loadSeeds() throws SQLException {
        try {
            return BuiltinExerciseSeed.load();
        } catch (IllegalStateException e) {
            throw new SQLException("生成内置动作种子失败：" + e.getMessage(), e);
        }
    }

    // ---- schema ----

    private static void ensureColumns(Connection connection) throws SQLException {
        addColumnIfMissing(connection, "plan_exercise", "exercise_id", "TEXT");
        addColumnIfMissing(connection, "training_record", "exercise_id", "TEXT");
    }

    private static void addColumnIfMissing(Connection connection, String table, String column,
                                           String definition) throws SQLException {
        if (!MigrationVerifier.tableExists(connection, table)
                || MigrationVerifier.columnExists(connection, table, column)) {
            return;
        }
        try (Statement statement = connection.createStatement()) {
            statement.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
        }
    }

    private static void ensureTables(Connection connection) throws SQLException {
        List<String> statements = List.of(
                """
                CREATE TABLE IF NOT EXISTS exercise (
                    exercise_id TEXT PRIMARY KEY,
                    name_zh TEXT NOT NULL,
                    name_en TEXT,
                    tracking_type TEXT NOT NULL,
                    equipment TEXT,
                    movement_pattern TEXT,
                    parent_exercise_id TEXT,
                    source TEXT NOT NULL,
                    license TEXT,
                    custom_flag INTEGER NOT NULL DEFAULT 0,
                    active INTEGER NOT NULL DEFAULT 1,
                    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS exercise_alias (
                    exercise_id TEXT NOT NULL,
                    alias TEXT NOT NULL,
                    normalized TEXT NOT NULL,
                    source TEXT NOT NULL,
                    confidence REAL,
                    PRIMARY KEY (exercise_id, normalized),
                    FOREIGN KEY (exercise_id) REFERENCES exercise(exercise_id) ON DELETE CASCADE
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS exercise_muscle (
                    exercise_id TEXT NOT NULL,
                    muscle_group TEXT NOT NULL,
                    role TEXT NOT NULL,
                    attribution TEXT,
                    version INTEGER NOT NULL DEFAULT 1,
                    PRIMARY KEY (exercise_id, muscle_group, role),
                    FOREIGN KEY (exercise_id) REFERENCES exercise(exercise_id) ON DELETE CASCADE
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS exercise_alternative (
                    exercise_id TEXT NOT NULL,
                    alternative_id TEXT NOT NULL,
                    reason TEXT,
                    PRIMARY KEY (exercise_id, alternative_id),
                    FOREIGN KEY (exercise_id) REFERENCES exercise(exercise_id) ON DELETE CASCADE,
                    FOREIGN KEY (alternative_id) REFERENCES exercise(exercise_id) ON DELETE CASCADE
                )
                """,
                """
                CREATE TABLE IF NOT EXISTS exercise_guide (
                    exercise_id TEXT PRIMARY KEY,
                    guide_key TEXT,
                    match_type TEXT NOT NULL,
                    source TEXT,
                    note TEXT,
                    FOREIGN KEY (exercise_id) REFERENCES exercise(exercise_id) ON DELETE CASCADE
                )
                """);
        try (Statement statement = connection.createStatement()) {
            for (String sql : statements) {
                statement.execute(sql);
            }
        }
    }

    /** v9 索引；公开给测试/后续维护复用，避免两处清单漂移。 */
    public static void createIndexes(Connection connection) throws SQLException {
        List<String> statements = List.of(
                "CREATE INDEX IF NOT EXISTS idx_exercise_alias_normalized"
                        + " ON exercise_alias(normalized)",
                "CREATE INDEX IF NOT EXISTS idx_exercise_tracking_type"
                        + " ON exercise(tracking_type)",
                "CREATE INDEX IF NOT EXISTS idx_exercise_equipment ON exercise(equipment)",
                "CREATE INDEX IF NOT EXISTS idx_exercise_muscle_group"
                        + " ON exercise_muscle(muscle_group, role)",
                "CREATE INDEX IF NOT EXISTS idx_plan_exercise_exercise_id"
                        + " ON plan_exercise(exercise_id)",
                "CREATE INDEX IF NOT EXISTS idx_training_record_exercise_id"
                        + " ON training_record(exercise_id)");
        try (Statement statement = connection.createStatement()) {
            for (String sql : statements) {
                statement.execute(sql);
            }
        }
    }

    // ---- seed builtins ----

    private static void seedBuiltins(Connection connection, List<SeedExercise> seeds)
            throws SQLException {
        String exerciseSql = "INSERT OR IGNORE INTO exercise (exercise_id, name_zh, name_en,"
                + " tracking_type, equipment, movement_pattern, parent_exercise_id, source, license,"
                + " custom_flag, active) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 0, 1)";
        String aliasSql = "INSERT OR IGNORE INTO exercise_alias (exercise_id, alias, normalized,"
                + " source, confidence) VALUES (?, ?, ?, ?, ?)";
        String muscleSql = "INSERT OR IGNORE INTO exercise_muscle (exercise_id, muscle_group,"
                + " role, attribution, version) VALUES (?, ?, ?, ?, ?)";
        String guideSql = "INSERT OR IGNORE INTO exercise_guide (exercise_id, guide_key,"
                + " match_type, source, note) VALUES (?, ?, ?, ?, ?)";
        try (PreparedStatement exercisePs = connection.prepareStatement(exerciseSql);
             PreparedStatement aliasPs = connection.prepareStatement(aliasSql);
             PreparedStatement musclePs = connection.prepareStatement(muscleSql);
             PreparedStatement guidePs = connection.prepareStatement(guideSql)) {
            for (SeedExercise seed : seeds) {
                ExerciseRecord record = seed.record();
                exercisePs.setString(1, record.exerciseId());
                exercisePs.setString(2, record.nameZh());
                exercisePs.setString(3, record.nameEn());
                exercisePs.setString(4, record.trackingType().name());
                exercisePs.setString(5, record.equipment());
                exercisePs.setString(6, record.movementPattern() == null
                        ? null : record.movementPattern().name());
                exercisePs.setString(7, record.parentExerciseId());
                exercisePs.setString(8, record.source().name());
                exercisePs.setString(9, record.license());
                exercisePs.addBatch();
                for (ExerciseAlias alias : seed.aliases()) {
                    aliasPs.setString(1, alias.exerciseId());
                    aliasPs.setString(2, alias.alias());
                    aliasPs.setString(3, alias.normalized());
                    aliasPs.setString(4, alias.source().name());
                    if (alias.confidence() == null) {
                        aliasPs.setNull(5, java.sql.Types.REAL);
                    } else {
                        aliasPs.setDouble(5, alias.confidence());
                    }
                    aliasPs.addBatch();
                }
                for (MuscleAttribution muscle : seed.muscles()) {
                    musclePs.setString(1, muscle.exerciseId());
                    musclePs.setString(2, muscle.muscleGroup().name());
                    musclePs.setString(3, muscle.role().name());
                    musclePs.setString(4, muscle.attribution());
                    musclePs.setInt(5, muscle.version());
                    musclePs.addBatch();
                }
                ExerciseTeaching teaching = seed.teaching();
                if (teaching != null) {
                    guidePs.setString(1, teaching.exerciseId());
                    guidePs.setString(2, teaching.guideKey());
                    guidePs.setString(3, teaching.matchType().name());
                    guidePs.setString(4, teaching.source());
                    guidePs.setString(5, teaching.note());
                    guidePs.addBatch();
                }
            }
            exercisePs.executeBatch();
            aliasPs.executeBatch();
            musclePs.executeBatch();
            guidePs.executeBatch();
        }
    }

    // ---- alternatives ----

    /** 单条动作的替代排序输入。 */
    private record AlternativeRow(String exerciseId, MuscleGroup primaryGroup,
                                  TrackingType trackingType, String equipment,
                                  MovementPattern pattern) {
    }

    private static void seedAlternatives(Connection connection) throws SQLException {
        if (!MigrationVerifier.tableExists(connection, "exercise_muscle")) {
            return;
        }
        List<AlternativeRow> rows = loadAlternativeRows(connection);
        Map<MuscleGroup, List<AlternativeRow>> byGroup = new EnumMap<>(MuscleGroup.class);
        for (AlternativeRow row : rows) {
            byGroup.computeIfAbsent(row.primaryGroup(), ignored -> new ArrayList<>()).add(row);
        }
        String insertSql = "INSERT OR IGNORE INTO exercise_alternative"
                + " (exercise_id, alternative_id, reason) VALUES (?, ?, ?)";
        try (PreparedStatement insert = connection.prepareStatement(insertSql)) {
            for (AlternativeRow row : rows) {
                List<AlternativeRow> candidates = new ArrayList<>(
                        byGroup.getOrDefault(row.primaryGroup(), List.of()));
                candidates.removeIf(candidate -> candidate.exerciseId().equals(row.exerciseId()));
                candidates.sort(Comparator
                        .comparingInt((AlternativeRow candidate) -> alternativeScore(row, candidate))
                        .reversed()
                        .thenComparing(AlternativeRow::exerciseId));
                int limit = Math.min(MAX_ALTERNATIVES, candidates.size());
                for (int i = 0; i < limit; i++) {
                    AlternativeRow candidate = candidates.get(i);
                    insert.setString(1, row.exerciseId());
                    insert.setString(2, candidate.exerciseId());
                    insert.setString(3, alternativeReason(row, candidate));
                    insert.addBatch();
                }
            }
            insert.executeBatch();
        }
    }

    private static List<AlternativeRow> loadAlternativeRows(Connection connection)
            throws SQLException {
        String sql = "SELECT e.exercise_id, e.tracking_type, e.equipment, e.movement_pattern,"
                + " m.muscle_group FROM exercise e LEFT JOIN exercise_muscle m"
                + " ON m.exercise_id = e.exercise_id AND m.role = 'PRIMARY'"
                + " WHERE e.source = 'BUILTIN' AND e.active = 1 ORDER BY e.exercise_id";
        List<AlternativeRow> rows = new ArrayList<>();
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(sql)) {
            while (rs.next()) {
                String group = rs.getString(5);
                if (group == null) {
                    continue;
                }
                TrackingType tracking = parseTracking(rs.getString(2));
                MovementPattern pattern = parsePattern(rs.getString(4));
                rows.add(new AlternativeRow(rs.getString(1), MuscleGroup.valueOf(group),
                        tracking, rs.getString(3), pattern));
            }
        }
        return rows;
    }

    private static int alternativeScore(AlternativeRow source, AlternativeRow candidate) {
        int score = 0;
        if (source.pattern() != null && source.pattern() == candidate.pattern()) {
            score += 4;
        }
        if (source.equipment() != null && source.equipment().equals(candidate.equipment())) {
            score += 2;
        }
        if (source.trackingType() == candidate.trackingType()) {
            score += 1;
        }
        return score;
    }

    private static String alternativeReason(AlternativeRow source, AlternativeRow candidate) {
        StringBuilder reason = new StringBuilder("同主肌群=").append(source.primaryGroup().name());
        if (source.pattern() != null && source.pattern() == candidate.pattern()) {
            reason.append("；同动作模式=").append(source.pattern().name());
        }
        if (source.equipment() != null && source.equipment().equals(candidate.equipment())
                && !"其他".equals(source.equipment())) {
            reason.append("；同器械").append(source.equipment());
        }
        reason.append("（规则生成的替代候选，非医学等价）");
        return reason.toString();
    }

    private static TrackingType parseTracking(String value) {
        if (value == null) {
            return TrackingType.CUSTOM;
        }
        try {
            return TrackingType.valueOf(value);
        } catch (IllegalArgumentException e) {
            return TrackingType.CUSTOM;
        }
    }

    private static MovementPattern parsePattern(String value) {
        if (value == null) {
            return null;
        }
        try {
            return MovementPattern.valueOf(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    // ---- historical backfill ----

    /** 映射统计（按行数；未知单独计数，不混进 H/M/L；reason* 为命中规则的行数）。 */
    private record MappingSummary(long planHigh, long planMedium, long planLow, long planUnknown,
                                  long planBlank, long recordHigh, long recordMedium, long recordLow,
                                  long recordUnknown, long recordBlank, long customCreated,
                                  long reasonNameZh, long reasonNameEn, long reasonAlias,
                                  long reasonVariant, long reasonContainment, long reasonSimilarity) {
        static final MappingSummary EMPTY = new MappingSummary(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
                0, 0, 0, 0, 0, 0);

        long mappedRows() {
            return planHigh + planMedium + planLow + planUnknown
                    + recordHigh + recordMedium + recordLow + recordUnknown;
        }

        long unknownRows() {
            return planUnknown + recordUnknown;
        }
    }

    private record ResolutionOutcome(String exerciseId, MatchConfidence confidence,
                                      boolean unknown, String rawName, String reasonCategory) {
    }

    private MappingSummary backfillHistory(Connection connection) throws SQLException {
        boolean planTable = MigrationVerifier.tableExists(connection, "plan_exercise")
                && MigrationVerifier.columnExists(connection, "plan_exercise", "exercise_id");
        boolean recordTable = MigrationVerifier.tableExists(connection, "training_record")
                && MigrationVerifier.columnExists(connection, "training_record", "exercise_id");
        Map<String, Long> planNames = planTable
                ? nameCounts(connection, "plan_exercise", "name") : Map.of();
        Map<String, Long> recordNames = recordTable
                ? nameCounts(connection, "training_record", "exercise_name") : Map.of();
        Set<String> names = new LinkedHashSet<>(planNames.keySet());
        names.addAll(recordNames.keySet());
        if (names.isEmpty()) {
            return MappingSummary.EMPTY;
        }
        ExerciseMatcher matcher = new ExerciseMatcher(loadExerciseRecords(connection));
        Map<String, ResolutionOutcome> outcomes = new LinkedHashMap<>();
        long customCreated = 0L;
        for (String rawName : names) {
            String raw = rawName == null ? "" : rawName;
            if (raw.isBlank()) {
                outcomes.put(rawName, new ResolutionOutcome(null, MatchConfidence.LOW, true, raw,
                        "blank"));
                continue;
            }
            ExerciseResolution resolution = matcher.match(raw);
            String exerciseId;
            if (resolution.unknown()) {
                exerciseId = resolution.customCandidateId();
                if (exerciseId == null) {
                    outcomes.put(rawName, new ResolutionOutcome(null, MatchConfidence.LOW, true, raw,
                            "blank"));
                    continue;
                }
                if (insertCustomExercise(connection, exerciseId, raw)) {
                    customCreated++;
                }
                outcomes.put(rawName, new ResolutionOutcome(exerciseId, MatchConfidence.LOW, true, raw,
                        "unknown"));
            } else {
                outcomes.put(rawName, new ResolutionOutcome(resolution.exerciseId(),
                        resolution.confidence(), false, raw, reasonCategory(resolution)));
            }
        }
        if (planTable) {
            applyBackfill(connection, "plan_exercise", "name", planNames, outcomes);
        }
        if (recordTable) {
            applyBackfill(connection, "training_record", "exercise_name", recordNames, outcomes);
        }
        long planHigh = 0;
        long planMedium = 0;
        long planLow = 0;
        long planUnknown = 0;
        long planBlank = 0;
        long recordHigh = 0;
        long recordMedium = 0;
        long recordLow = 0;
        long recordUnknown = 0;
        long recordBlank = 0;
        for (Map.Entry<String, Long> entry : planNames.entrySet()) {
            ResolutionOutcome outcome = outcomes.get(entry.getKey());
            long rows = entry.getValue();
            if (outcome == null || outcome.exerciseId() == null) {
                planBlank += rows;
            } else if (outcome.unknown()) {
                planUnknown += rows;
            } else if (outcome.confidence() == MatchConfidence.HIGH) {
                planHigh += rows;
            } else if (outcome.confidence() == MatchConfidence.MEDIUM) {
                planMedium += rows;
            } else {
                planLow += rows;
            }
        }
        for (Map.Entry<String, Long> entry : recordNames.entrySet()) {
            ResolutionOutcome outcome = outcomes.get(entry.getKey());
            long rows = entry.getValue();
            if (outcome == null || outcome.exerciseId() == null) {
                recordBlank += rows;
            } else if (outcome.unknown()) {
                recordUnknown += rows;
            } else if (outcome.confidence() == MatchConfidence.HIGH) {
                recordHigh += rows;
            } else if (outcome.confidence() == MatchConfidence.MEDIUM) {
                recordMedium += rows;
            } else {
                recordLow += rows;
            }
        }
        long reasonNameZh = 0L;
        long reasonNameEn = 0L;
        long reasonAlias = 0L;
        long reasonVariant = 0L;
        long reasonContainment = 0L;
        long reasonSimilarity = 0L;
        for (Map.Entry<String, Long> entry : planNames.entrySet()) {
            String category = categoryOf(outcomes.get(entry.getKey()));
            long rows = entry.getValue();
            switch (category) {
                case "nameZh" -> reasonNameZh += rows;
                case "nameEn" -> reasonNameEn += rows;
                case "alias" -> reasonAlias += rows;
                case "variant" -> reasonVariant += rows;
                case "containment" -> reasonContainment += rows;
                case "similarity" -> reasonSimilarity += rows;
                default -> { }
            }
        }
        for (Map.Entry<String, Long> entry : recordNames.entrySet()) {
            String category = categoryOf(outcomes.get(entry.getKey()));
            long rows = entry.getValue();
            switch (category) {
                case "nameZh" -> reasonNameZh += rows;
                case "nameEn" -> reasonNameEn += rows;
                case "alias" -> reasonAlias += rows;
                case "variant" -> reasonVariant += rows;
                case "containment" -> reasonContainment += rows;
                case "similarity" -> reasonSimilarity += rows;
                default -> { }
            }
        }
        return new MappingSummary(planHigh, planMedium, planLow, planUnknown, planBlank,
                recordHigh, recordMedium, recordLow, recordUnknown, recordBlank, customCreated,
                reasonNameZh, reasonNameEn, reasonAlias, reasonVariant, reasonContainment,
                reasonSimilarity);
    }

    private static String categoryOf(ResolutionOutcome outcome) {
        return outcome == null || outcome.reasonCategory() == null ? "" : outcome.reasonCategory();
    }

    /** 从解析 reasons 提取可审计的命中规则类别（用于迁移报告计数）。 */
    private static String reasonCategory(ExerciseResolution resolution) {
        if (resolution.unknown()) {
            return "unknown";
        }
        String first = resolution.reasons().isEmpty() ? "" : resolution.reasons().get(0);
        if (first.contains("中文名")) {
            return "nameZh";
        }
        if (first.contains("英文名")) {
            return "nameEn";
        }
        if (first.contains("别名")) {
            return "alias";
        }
        if (first.contains("版本")) {
            return "variant";
        }
        if (first.contains("包含")) {
            return "containment";
        }
        if (first.contains("相似度")) {
            return "similarity";
        }
        return "other";
    }

    private static Map<String, Long> nameCounts(Connection connection, String table,
                                                String nameColumn) throws SQLException {
        String sql = "SELECT " + nameColumn + " AS raw_name, COUNT(*) AS rows FROM " + table
                + " WHERE exercise_id IS NULL AND " + nameColumn + " IS NOT NULL"
                + " GROUP BY " + nameColumn;
        Map<String, Long> counts = new LinkedHashMap<>();
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(sql)) {
            while (rs.next()) {
                counts.put(rs.getString("raw_name"), rs.getLong("rows"));
            }
        }
        return counts;
    }

    private static void applyBackfill(Connection connection, String table, String nameColumn,
                                      Map<String, Long> nameCounts,
                                      Map<String, ResolutionOutcome> outcomes) throws SQLException {
        String sql = "UPDATE " + table + " SET exercise_id = ?"
                + " WHERE exercise_id IS NULL AND " + nameColumn + " = ?";
        try (PreparedStatement update = connection.prepareStatement(sql)) {
            int pending = 0;
            for (String rawName : nameCounts.keySet()) {
                ResolutionOutcome outcome = outcomes.get(rawName);
                if (outcome == null || outcome.exerciseId() == null) {
                    continue;
                }
                update.setString(1, outcome.exerciseId());
                update.setString(2, rawName);
                update.addBatch();
                pending++;
                if (pending >= 200) {
                    update.executeBatch();
                    pending = 0;
                }
            }
            if (pending > 0) {
                update.executeBatch();
            }
        }
    }

    /** 读取当前动作库（含别名）构造匹配器；未知名称解析为确定性 USER 自定义行。 */
    private static List<ExerciseRecord> loadExerciseRecords(Connection connection)
            throws SQLException {
        Map<String, ExerciseSource> sources = new LinkedHashMap<>();
        Map<String, String> names = new LinkedHashMap<>();
        Map<String, String> englishNames = new LinkedHashMap<>();
        List<String> ids = new ArrayList<>();
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT exercise_id, name_zh, name_en, source"
                     + " FROM exercise ORDER BY exercise_id")) {
            while (rs.next()) {
                String id = rs.getString(1);
                ids.add(id);
                names.put(id, rs.getString(2));
                englishNames.put(id, rs.getString(3));
                sources.put(id, parseSource(rs.getString(4)));
            }
        }
        Map<String, List<String>> aliases = new HashMap<>();
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT exercise_id, alias FROM exercise_alias"
                     + " ORDER BY exercise_id, alias")) {
            while (rs.next()) {
                aliases.computeIfAbsent(rs.getString(1), ignored -> new ArrayList<>())
                        .add(rs.getString(2));
            }
        }
        List<ExerciseRecord> records = new ArrayList<>(ids.size());
        for (String id : ids) {
            records.add(new ExerciseRecord(id, names.get(id), englishNames.get(id),
                    aliases.getOrDefault(id, List.of()), TrackingType.CUSTOM, null, null,
                    List.of(), List.of(), null, sources.get(id), null,
                    sources.get(id) != ExerciseSource.BUILTIN, true));
        }
        return records;
    }

    private static ExerciseSource parseSource(String value) {
        if (value == null) {
            return ExerciseSource.BUILTIN;
        }
        try {
            return ExerciseSource.valueOf(value);
        } catch (IllegalArgumentException e) {
            return ExerciseSource.IMPORT;
        }
    }

    /** 写入未知动作的 USER/custom 行；返回是否新建（已存在返回 false，保证幂等）。 */
    private static boolean insertCustomExercise(Connection connection, String exerciseId,
                                                String rawName) throws SQLException {
        String nameZh = rawName == null ? "" : rawName.trim();
        if (nameZh.isEmpty()) {
            return false;
        }
        String insertSql = "INSERT OR IGNORE INTO exercise (exercise_id, name_zh, name_en,"
                + " tracking_type, equipment, movement_pattern, parent_exercise_id, source, license,"
                + " custom_flag, active) VALUES (?, ?, NULL, ?, NULL, NULL, NULL, 'USER', NULL, 1, 1)";
        try (PreparedStatement insert = connection.prepareStatement(insertSql)) {
            insert.setString(1, exerciseId);
            insert.setString(2, nameZh);
            insert.setString(3, CUSTOM_TRACKING);
            int created = insert.executeUpdate();
            if (created == 0) {
                return false;
            }
        }
        String aliasKey = ExerciseIds.matchKey(nameZh);
        if (!aliasKey.isBlank()) {
            try (PreparedStatement alias = connection.prepareStatement(
                    "INSERT OR IGNORE INTO exercise_alias (exercise_id, alias, normalized, source,"
                            + " confidence) VALUES (?, ?, ?, 'USER', 1.0)")) {
                alias.setString(1, exerciseId);
                alias.setString(2, nameZh);
                alias.setString(3, aliasKey);
                alias.executeUpdate();
            }
        }
        return true;
    }

    // ---- self check ----

    /** v9 自检：关键不变量不满足时返回问题列表（apply 中抛异常回滚）。 */
    public static List<String> verify(Connection connection, int expectedBuiltinCount)
            throws SQLException {
        List<String> problems = new ArrayList<>();
        for (String table : List.of("exercise", "exercise_alias", "exercise_muscle",
                "exercise_alternative", "exercise_guide")) {
            if (!MigrationVerifier.tableExists(connection, table)) {
                problems.add("缺少 v9 表：" + table);
            }
        }
        if (!problems.isEmpty()) {
            return problems;
        }
        long builtin = scalar(connection, "SELECT COUNT(*) FROM exercise WHERE source = 'BUILTIN'");
        if (builtin != expectedBuiltinCount) {
            problems.add("内置动作行数 " + builtin + " != 期望 " + expectedBuiltinCount);
        }
        long duplicateNames = scalar(connection, "SELECT COUNT(*) FROM (SELECT name_zh FROM exercise"
                + " WHERE source = 'BUILTIN' GROUP BY name_zh HAVING COUNT(*) > 1)");
        if (duplicateNames > 0) {
            problems.add("重复内置中文名 " + duplicateNames + " 组");
        }
        long duplicateAliases = scalar(connection, "SELECT COUNT(*) FROM (SELECT exercise_id,"
                + " normalized FROM exercise_alias GROUP BY exercise_id, normalized HAVING COUNT(*) > 1)");
        if (duplicateAliases > 0) {
            problems.add("别名归一化重复 " + duplicateAliases + " 组");
        }
        long badGuide = scalar(connection, "SELECT COUNT(*) FROM exercise_guide"
                + " WHERE match_type IN ('EXACT','REUSED')"
                + " AND (guide_key IS NULL OR trim(guide_key) = '')");
        if (badGuide > 0) {
            problems.add("已映射教学缺 guide_key " + badGuide + " 行");
        }
        long selfAlternative = scalar(connection, "SELECT COUNT(*) FROM exercise_alternative"
                + " WHERE exercise_id = alternative_id");
        if (selfAlternative > 0) {
            problems.add("替代动作指向自身 " + selfAlternative + " 行");
        }
        if (MigrationVerifier.columnExists(connection, "plan_exercise", "exercise_id")) {
            long unmapped = scalar(connection, "SELECT COUNT(*) FROM plan_exercise"
                    + " WHERE exercise_id IS NULL AND name IS NOT NULL AND trim(name) <> ''");
            if (unmapped > 0) {
                problems.add("plan_exercise 未映射 " + unmapped + " 行");
            }
            long orphans = scalar(connection, "SELECT COUNT(*) FROM plan_exercise e"
                    + " LEFT JOIN exercise x ON x.exercise_id = e.exercise_id"
                    + " WHERE e.exercise_id IS NOT NULL AND x.exercise_id IS NULL");
            if (orphans > 0) {
                problems.add("plan_exercise.exercise_id 孤儿 " + orphans + " 行");
            }
        }
        if (MigrationVerifier.columnExists(connection, "training_record", "exercise_id")) {
            long unmapped = scalar(connection, "SELECT COUNT(*) FROM training_record"
                    + " WHERE exercise_id IS NULL AND exercise_name IS NOT NULL"
                    + " AND trim(exercise_name) <> ''");
            if (unmapped > 0) {
                problems.add("training_record 未映射 " + unmapped + " 行");
            }
            long orphans = scalar(connection, "SELECT COUNT(*) FROM training_record r"
                    + " LEFT JOIN exercise x ON x.exercise_id = r.exercise_id"
                    + " WHERE r.exercise_id IS NOT NULL AND x.exercise_id IS NULL");
            if (orphans > 0) {
                problems.add("training_record.exercise_id 孤儿 " + orphans + " 行");
            }
        }
        Map<String, Long> guideByExercise = new HashMap<>();
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT exercise_id FROM exercise_guide")) {
            while (rs.next()) {
                guideByExercise.put(rs.getString(1), 1L);
            }
        }
        Map<String, String> builtinIdByName = new HashMap<>();
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT exercise_id, name_zh FROM exercise"
                     + " WHERE source = 'BUILTIN'")) {
            while (rs.next()) {
                builtinIdByName.put(rs.getString(2), rs.getString(1));
            }
        }
        for (CommonExercises.CommonExercise common : CommonExercises.all()) {
            String id = builtinIdByName.get(common.nameZh());
            if (id == null) {
                problems.add("常用动作不在内置库：" + common.nameZh());
            } else if (!guideByExercise.containsKey(id)) {
                problems.add("常用动作缺少教学映射（含 TODO）：" + common.nameZh());
            }
        }
        return problems;
    }

    private static long scalar(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(sql)) {
            return rs.next() ? rs.getLong(1) : 0L;
        }
    }

    // ---- migration report ----

    @Override
    public Map<String, Long> reportCounts(Connection connection) throws SQLException {
        Map<String, Long> counts = new LinkedHashMap<>();
        long builtin = scalar(connection, "SELECT COUNT(*) FROM exercise WHERE source = 'BUILTIN'");
        long custom = scalar(connection, "SELECT COUNT(*) FROM exercise WHERE custom_flag = 1");
        counts.put("builtinExerciseCount", builtin);
        counts.put("customExerciseCount", custom);
        counts.put("exerciseRows", scalar(connection, "SELECT COUNT(*) FROM exercise"));
        counts.put("aliasRows", scalar(connection, "SELECT COUNT(*) FROM exercise_alias"));
        counts.put("primaryMuscleRows", scalar(connection, "SELECT COUNT(*) FROM exercise_muscle"
                + " WHERE role = 'PRIMARY'"));
        counts.put("secondaryMuscleRows", scalar(connection, "SELECT COUNT(*) FROM exercise_muscle"
                + " WHERE role = 'SECONDARY'"));
        counts.put("alternativeRows", scalar(connection, "SELECT COUNT(*) FROM exercise_alternative"));
        counts.put("guideExactRows", scalar(connection, "SELECT COUNT(*) FROM exercise_guide"
                + " WHERE match_type = 'EXACT'"));
        counts.put("guideReusedRows", scalar(connection, "SELECT COUNT(*) FROM exercise_guide"
                + " WHERE match_type = 'REUSED'"));
        counts.put("guideTodoRows", scalar(connection, "SELECT COUNT(*) FROM exercise_guide"
                + " WHERE match_type = 'TODO'"));
        counts.put("englishNameRows", scalar(connection, "SELECT COUNT(*) FROM exercise"
                + " WHERE name_en IS NOT NULL"));
        counts.put("parentExerciseRows", scalar(connection, "SELECT COUNT(*) FROM exercise"
                + " WHERE parent_exercise_id IS NOT NULL"));
        MappingSummary summary = lastSummary == null ? MappingSummary.EMPTY : lastSummary;
        counts.put("planExerciseMappedHigh", summary.planHigh());
        counts.put("planExerciseMappedMedium", summary.planMedium());
        counts.put("planExerciseMappedLow", summary.planLow());
        counts.put("planExerciseMappedUnknown", summary.planUnknown());
        counts.put("planExerciseBlankName", summary.planBlank());
        counts.put("trainingRecordMappedHigh", summary.recordHigh());
        counts.put("trainingRecordMappedMedium", summary.recordMedium());
        counts.put("trainingRecordMappedLow", summary.recordLow());
        counts.put("trainingRecordMappedUnknown", summary.recordUnknown());
        counts.put("trainingRecordBlankName", summary.recordBlank());
        counts.put("mappedRows", summary.mappedRows());
        counts.put("unknownRows", summary.unknownRows());
        counts.put("customCreatedRows", summary.customCreated());
        counts.put("mappedByNameZhRows", summary.reasonNameZh());
        counts.put("mappedByNameEnRows", summary.reasonNameEn());
        counts.put("mappedByAliasRows", summary.reasonAlias());
        counts.put("mappedByVariantRows", summary.reasonVariant());
        counts.put("mappedByContainmentRows", summary.reasonContainment());
        counts.put("mappedBySimilarityRows", summary.reasonSimilarity());
        if (MigrationVerifier.columnExists(connection, "plan_exercise", "exercise_id")) {
            counts.put("planExerciseUnmapped", scalar(connection, "SELECT COUNT(*) FROM plan_exercise"
                    + " WHERE exercise_id IS NULL AND name IS NOT NULL AND trim(name) <> ''"));
        }
        if (MigrationVerifier.columnExists(connection, "training_record", "exercise_id")) {
            counts.put("trainingRecordUnmapped", scalar(connection, "SELECT COUNT(*) FROM training_record"
                    + " WHERE exercise_id IS NULL AND exercise_name IS NOT NULL"
                    + " AND trim(exercise_name) <> ''"));
        }
        return counts;
    }

    @Override
    public List<String> reportWarnings(Connection connection) throws SQLException {
        List<String> warnings = new ArrayList<>();
        long todo = CommonExercises.todoCount();
        if (todo > 0) {
            List<String> names = CommonExercises.all().stream()
                    .filter(entry -> entry.guideMatchType() == GuideMatchType.TODO)
                    .map(CommonExercises.CommonExercise::nameZh).limit(12).toList();
            warnings.add("常用动作教学待补 " + todo + "/" + CommonExercises.EXPECTED_COUNT
                    + "（已标 TODO，未伪造教学）：" + String.join("、", names)
                    + (todo > names.size() ? " 等" : ""));
        }
        MappingSummary summary = lastSummary == null ? MappingSummary.EMPTY : lastSummary;
        if (summary.unknownRows() > 0) {
            warnings.add("历史动作名称未知 " + summary.unknownRows()
                    + " 行，已保留为 USER/custom 确定性动作（exerciseId 与内置命名空间隔离），"
                    + "需在 UI 人工确认或后续补别名");
        }
        long low = summary.planLow() + summary.recordLow();
        if (low > 0) {
            warnings.add("历史动作名称低置信映射 " + low + " 行（别名歧义/模糊），需人工确认");
        }
        return warnings;
    }

    /** 最近一次迁移的映射统计（测试可直接读取）。 */
    MappingSummary mappingSummary() {
        return lastSummary == null ? MappingSummary.EMPTY : lastSummary;
    }
}
