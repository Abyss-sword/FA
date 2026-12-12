package storage;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import domain.exercise.AliasSource;
import domain.exercise.ExerciseAlias;
import domain.exercise.ExerciseAlternative;
import domain.exercise.ExerciseIds;
import domain.exercise.ExerciseMatcher;
import domain.exercise.ExerciseMetaAdapter;
import domain.exercise.ExerciseRecord;
import domain.exercise.ExerciseResolution;
import domain.exercise.ExerciseSource;
import domain.exercise.ExerciseTeaching;
import domain.exercise.GuideMatchType;
import domain.exercise.MatchConfidence;
import domain.exercise.MovementPattern;
import domain.exercise.MuscleAttribution;
import domain.exercise.MuscleRole;
import intelligence.ExerciseMeta;
import intelligence.ExerciseMetaPort;
import intelligence.TrackingType;
import model.MuscleGroup;

/**
 * 动作库持久化（M2 EX-01）：exercise / exercise_alias / exercise_muscle /
 * exercise_alternative / exercise_guide 的读写，以及供 UI/AI/ALG 使用的查询。
 *
 * <p>表结构由 v9 迁移创建；本类只做读写与只读匹配，不生成业务规则。
 * 未知字段保持 NULL/空列表；不伪造英文名、许可、器械或协同肌群。</p>
 *
 * <p>线程安全：读操作每次独立连接；写操作走 {@link Database#inTransaction}。
 * 内部只缓存一个只读 {@link ExerciseMatcher}，写操作后失效重建。</p>
 */
public final class ExerciseStorage {

    private static final String EXERCISE_COLUMNS = "exercise_id, name_zh, name_en,"
            + " tracking_type, equipment, movement_pattern, parent_exercise_id, source, license,"
            + " custom_flag, active";

    private volatile ExerciseMatcher cachedMatcher;

    /** 按稳定 ID 查询（含别名/肌群快照）。 */
    public Optional<ExerciseRecord> findById(String exerciseId) {
        if (exerciseId == null || exerciseId.isBlank()) {
            return Optional.empty();
        }
        try (Connection connection = Database.getConnection()) {
            List<ExerciseRecord> records = loadRecords(connection, " WHERE exercise_id = ?",
                    List.of(exerciseId.trim()));
            return records.isEmpty() ? Optional.empty() : Optional.of(records.get(0));
        } catch (SQLException e) {
            throw new StorageException("读取动作失败：" + exerciseId, e);
        }
    }

    /** 按名称查询：规范中文名/英文名/别名归一化键。 */
    public Optional<ExerciseRecord> findByName(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            return Optional.empty();
        }
        String trimmed = rawName.trim();
        String key = ExerciseIds.matchKey(trimmed);
        try (Connection connection = Database.getConnection()) {
            List<ExerciseRecord> records = loadRecords(connection,
                    " WHERE name_zh = ? OR lower(name_en) = lower(?) OR exercise_id IN"
                            + " (SELECT exercise_id FROM exercise_alias WHERE normalized = ?)",
                    List.of(trimmed, trimmed, key));
            if (!records.isEmpty()) {
                return Optional.of(records.get(0));
            }
            String variant = ExerciseIds.matchKey(ExerciseIds.variantBaseName(trimmed));
            if (!variant.isBlank() && !variant.equals(key)) {
                records = loadRecords(connection,
                        " WHERE exercise_id IN (SELECT exercise_id FROM exercise_alias"
                                + " WHERE normalized = ?)",
                        List.of(variant));
                if (!records.isEmpty()) {
                    return Optional.of(records.get(0));
                }
            }
            return Optional.empty();
        } catch (SQLException e) {
            throw new StorageException("按名称读取动作失败：" + rawName, e);
        }
    }

    /**
     * 宽松查找：先精确（名称/英文名/别名/版本变式），再用内存匹配器做 HIGH/MEDIUM 匹配；
     * 找不到返回 empty（未知不猜测）。供 {@link ExerciseMetaPort} 与 UI 使用。
     */
    public Optional<ExerciseRecord> lookup(String rawName) {
        Optional<ExerciseRecord> direct = findByName(rawName);
        if (direct.isPresent()) {
            return direct;
        }
        if (rawName == null || rawName.isBlank()) {
            return Optional.empty();
        }
        ExerciseResolution resolution = matcher().match(rawName);
        if (resolution.matched() && resolution.confidence() != MatchConfidence.LOW) {
            return findById(resolution.exerciseId());
        }
        return Optional.empty();
    }

    /** 全部动作（按中文名排序，含别名/肌群）。 */
    public List<ExerciseRecord> all() {
        try (Connection connection = Database.getConnection()) {
            return loadRecords(connection, " ORDER BY name_zh", List.of());
        } catch (SQLException e) {
            throw new StorageException("读取动作库失败", e);
        }
    }

    /** 搜索：中文名/英文名/别名包含匹配；q 为空时返回前 limit 条。 */
    public List<ExerciseRecord> search(String q, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 500));
        if (q == null || q.isBlank()) {
            try (Connection connection = Database.getConnection()) {
                return loadRecords(connection, " ORDER BY name_zh LIMIT ?",
                        List.of(Integer.valueOf(safeLimit)));
            } catch (SQLException e) {
                throw new StorageException("读取动作库失败", e);
            }
        }
        String trimmed = q.trim();
        String key = ExerciseIds.matchKey(trimmed);
        try (Connection connection = Database.getConnection()) {
            return loadRecords(connection,
                    " WHERE name_zh LIKE ? OR lower(name_en) LIKE lower(?) OR exercise_id IN"
                            + " (SELECT exercise_id FROM exercise_alias WHERE normalized LIKE ?)"
                            + " ORDER BY name_zh LIMIT ?",
                    List.of("%" + trimmed + "%", "%" + trimmed + "%", "%" + key + "%",
                            Integer.valueOf(safeLimit)));
        } catch (SQLException e) {
            throw new StorageException("搜索动作失败：" + q, e);
        }
    }

    /** 某动作的全部别名（含规范名）。 */
    public List<ExerciseAlias> aliases(String exerciseId) {
        if (exerciseId == null || exerciseId.isBlank()) {
            return List.of();
        }
        String sql = "SELECT exercise_id, alias, normalized, source, confidence"
                + " FROM exercise_alias WHERE exercise_id = ? ORDER BY normalized";
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, exerciseId.trim());
            List<ExerciseAlias> aliases = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    double confidence = rs.getDouble("confidence");
                    Double confidenceValue = rs.wasNull() ? null : confidence;
                    aliases.add(new ExerciseAlias(rs.getString(1), rs.getString(2),
                            rs.getString(3), parseAliasSource(rs.getString(4)), confidenceValue));
                }
            }
            return aliases;
        } catch (SQLException e) {
            throw new StorageException("读取动作别名失败：" + exerciseId, e);
        }
    }

    /** 某动作的多对多肌群归属。 */
    public List<MuscleAttribution> muscles(String exerciseId) {
        if (exerciseId == null || exerciseId.isBlank()) {
            return List.of();
        }
        String sql = "SELECT muscle_group, role, attribution, version FROM exercise_muscle"
                + " WHERE exercise_id = ? ORDER BY role, muscle_group";
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, exerciseId.trim());
            List<MuscleAttribution> muscles = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    muscles.add(new MuscleAttribution(exerciseId.trim(),
                            MuscleGroup.valueOf(rs.getString(1)),
                            MuscleRole.valueOf(rs.getString(2)), rs.getString(3), rs.getInt(4)));
                }
            }
            return muscles;
        } catch (SQLException e) {
            throw new StorageException("读取动作肌群失败：" + exerciseId, e);
        }
    }

    /** 某动作的替代候选（规则生成；可能为空）。 */
    public List<ExerciseAlternative> alternatives(String exerciseId) {
        if (exerciseId == null || exerciseId.isBlank()) {
            return List.of();
        }
        String sql = "SELECT exercise_id, alternative_id, reason FROM exercise_alternative"
                + " WHERE exercise_id = ? ORDER BY alternative_id";
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, exerciseId.trim());
            List<ExerciseAlternative> alternatives = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    alternatives.add(new ExerciseAlternative(rs.getString(1), rs.getString(2),
                            rs.getString(3)));
                }
            }
            return alternatives;
        } catch (SQLException e) {
            throw new StorageException("读取替代动作失败：" + exerciseId, e);
        }
    }

    /** 替代候选的完整动作记录（UI 展示用）；候选缺失时跳过。 */
    public List<ExerciseRecord> alternativeRecords(String exerciseId) {
        List<ExerciseRecord> records = new ArrayList<>();
        for (ExerciseAlternative alternative : alternatives(exerciseId)) {
            findById(alternative.alternativeId()).ifPresent(records::add);
        }
        return records;
    }

    /** 某动作的教学映射（EXACT/REUSED/TODO）；没有映射时返回 empty。 */
    public Optional<ExerciseTeaching> teaching(String exerciseId) {
        if (exerciseId == null || exerciseId.isBlank()) {
            return Optional.empty();
        }
        String sql = "SELECT guide_key, match_type, source, note FROM exercise_guide"
                + " WHERE exercise_id = ?";
        try (Connection connection = Database.getConnection();
             PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, exerciseId.trim());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                GuideMatchType matchType = GuideMatchType.valueOf(rs.getString(2));
                String guideKey = rs.getString(1);
                if (matchType == GuideMatchType.TODO) {
                    guideKey = null;
                }
                return Optional.of(new ExerciseTeaching(exerciseId.trim(), guideKey, matchType,
                        rs.getString(3), rs.getString(4)));
            }
        } catch (SQLException e) {
            throw new StorageException("读取动作教学失败：" + exerciseId, e);
        }
    }

    /** ALG 引擎端口适配（按名称/别名匹配，未知返回 empty，不伪造肌群）。 */
    public ExerciseMetaPort metaPort() {
        return new ExerciseMetaAdapter(this::lookup);
    }

    /** 按 ID 取 ALG 元数据。 */
    public Optional<ExerciseMeta> metaById(String exerciseId) {
        return findById(exerciseId).map(ExerciseMetaAdapter::toMeta);
    }

    /** 新建/更新动作基础行（不自动改别名/肌群；供导入/自定义动作使用）。 */
    public ExerciseRecord save(ExerciseRecord record) {
        if (record == null) {
            throw new StorageException("动作记录不能为空");
        }
        Database.inTransaction(connection -> {
            try (PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO exercise (" + EXERCISE_COLUMNS + ") VALUES (?,?,?,?,?,?,?,?,?,?,?)"
                            + " ON CONFLICT(exercise_id) DO UPDATE SET name_zh = excluded.name_zh,"
                            + " name_en = excluded.name_en, tracking_type = excluded.tracking_type,"
                            + " equipment = excluded.equipment,"
                            + " movement_pattern = excluded.movement_pattern,"
                            + " parent_exercise_id = excluded.parent_exercise_id,"
                            + " source = excluded.source, license = excluded.license,"
                            + " custom_flag = excluded.custom_flag, active = excluded.active")) {
                int index = bindRecord(ps, record);
                if (index != 12) {
                    throw new IllegalStateException("动作写入参数数量不一致");
                }
                ps.executeUpdate();
            }
            return null;
        }, "保存动作失败：" + record.exerciseId());
        invalidateMatcher();
        return findById(record.exerciseId()).orElse(record);
    }

    /** 注册用户自定义动作（确定性 ID；同名已存在则直接返回）。 */
    public ExerciseRecord registerCustom(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            throw new StorageException("自定义动作名称不能为空");
        }
        String name = rawName.trim();
        String exerciseId = ExerciseIds.customId(name);
        Optional<ExerciseRecord> existing = findById(exerciseId);
        if (existing.isPresent()) {
            return existing.get();
        }
        ExerciseRecord record = new ExerciseRecord(exerciseId, name, null, List.of(name),
                TrackingType.CUSTOM, null, null, List.of(), List.of(), null,
                ExerciseSource.USER, null, true, true);
        save(record);
        addAlias(exerciseId, name, AliasSource.USER, 1.0);
        return findById(exerciseId).orElse(record);
    }

    /** 新增/校正别名；同名归一化键会从其它动作移到本动作（人工确认语义），并刷新匹配缓存。 */
    public void addAlias(String exerciseId, String alias, AliasSource source, Double confidence) {
        if (exerciseId == null || exerciseId.isBlank() || alias == null || alias.isBlank()) {
            return;
        }
        ExerciseAlias value = new ExerciseAlias(exerciseId.trim(), alias, null,
                source, confidence);
        Database.inTransaction(connection -> {
            try (PreparedStatement delete = connection.prepareStatement(
                    "DELETE FROM exercise_alias WHERE normalized = ? AND exercise_id <> ?")) {
                delete.setString(1, value.normalized());
                delete.setString(2, value.exerciseId());
                delete.executeUpdate();
            }
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT OR REPLACE INTO exercise_alias (exercise_id, alias, normalized,"
                            + " source, confidence) VALUES (?, ?, ?, ?, ?)")) {
                insert.setString(1, value.exerciseId());
                insert.setString(2, value.alias());
                insert.setString(3, value.normalized());
                insert.setString(4, value.source().name());
                if (value.confidence() == null) {
                    insert.setNull(5, java.sql.Types.REAL);
                } else {
                    insert.setDouble(5, value.confidence());
                }
                insert.executeUpdate();
            }
            return null;
        }, "保存动作别名失败：" + exerciseId);
        invalidateMatcher();
    }

    /** 替换某动作的别名集合（用于导入/维护）。 */
    public void replaceAliases(String exerciseId, List<ExerciseAlias> values) {
        if (exerciseId == null || exerciseId.isBlank()) {
            return;
        }
        Database.inTransaction(connection -> {
            try (PreparedStatement delete = connection.prepareStatement(
                    "DELETE FROM exercise_alias WHERE exercise_id = ?")) {
                delete.setString(1, exerciseId.trim());
                delete.executeUpdate();
            }
            if (values != null) {
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT OR REPLACE INTO exercise_alias (exercise_id, alias, normalized,"
                                + " source, confidence) VALUES (?, ?, ?, ?, ?)")) {
                    for (ExerciseAlias value : values) {
                        insert.setString(1, exerciseId.trim());
                        insert.setString(2, value.alias());
                        insert.setString(3, value.normalized());
                        insert.setString(4, value.source().name());
                        if (value.confidence() == null) {
                            insert.setNull(5, java.sql.Types.REAL);
                        } else {
                            insert.setDouble(5, value.confidence());
                        }
                        insert.addBatch();
                    }
                    insert.executeBatch();
                }
            }
            return null;
        }, "替换动作别名失败：" + exerciseId);
        invalidateMatcher();
    }

    /** 替换某动作的多对多肌群归属。 */
    public void replaceMuscles(String exerciseId, List<MuscleAttribution> values) {
        if (exerciseId == null || exerciseId.isBlank()) {
            return;
        }
        Database.inTransaction(connection -> {
            try (PreparedStatement delete = connection.prepareStatement(
                    "DELETE FROM exercise_muscle WHERE exercise_id = ?")) {
                delete.setString(1, exerciseId.trim());
                delete.executeUpdate();
            }
            if (values != null) {
                try (PreparedStatement insert = connection.prepareStatement(
                        "INSERT OR REPLACE INTO exercise_muscle (exercise_id, muscle_group, role,"
                                + " attribution, version) VALUES (?, ?, ?, ?, ?)")) {
                    for (MuscleAttribution value : values) {
                        insert.setString(1, exerciseId.trim());
                        insert.setString(2, value.muscleGroup().name());
                        insert.setString(3, value.role().name());
                        insert.setString(4, value.attribution());
                        insert.setInt(5, value.version());
                        insert.addBatch();
                    }
                    insert.executeBatch();
                }
            }
            return null;
        }, "替换动作肌群失败：" + exerciseId);
        invalidateMatcher();
    }

    // ---- internal ----

    private ExerciseMatcher matcher() {
        ExerciseMatcher matcher = cachedMatcher;
        if (matcher != null) {
            return matcher;
        }
        synchronized (this) {
            if (cachedMatcher == null) {
                cachedMatcher = new ExerciseMatcher(all());
            }
            return cachedMatcher;
        }
    }

    private void invalidateMatcher() {
        cachedMatcher = null;
    }

    private static int bindRecord(PreparedStatement ps, ExerciseRecord record) throws SQLException {
        int index = 1;
        ps.setString(index++, record.exerciseId());
        ps.setString(index++, record.nameZh());
        ps.setString(index++, record.nameEn());
        ps.setString(index++, record.trackingType().name());
        ps.setString(index++, record.equipment());
        ps.setString(index++, record.movementPattern() == null
                ? null : record.movementPattern().name());
        ps.setString(index++, record.parentExerciseId());
        ps.setString(index++, record.source().name());
        ps.setString(index++, record.license());
        ps.setInt(index++, record.customFlag() ? 1 : 0);
        ps.setInt(index++, record.active() ? 1 : 0);
        return index;
    }

    private static List<ExerciseRecord> loadRecords(Connection connection, String suffix,
                                                    List<?> parameters) throws SQLException {
        String sql = "SELECT " + EXERCISE_COLUMNS + " FROM exercise" + suffix;
        Map<String, String> names = new LinkedHashMap<>();
        Map<String, String> englishNames = new HashMap<>();
        Map<String, TrackingType> tracking = new HashMap<>();
        Map<String, String> equipment = new HashMap<>();
        Map<String, MovementPattern> patterns = new HashMap<>();
        Map<String, String> parents = new HashMap<>();
        Map<String, ExerciseSource> sources = new HashMap<>();
        Map<String, String> licenses = new HashMap<>();
        Map<String, Boolean> customFlags = new HashMap<>();
        Map<String, Boolean> actives = new HashMap<>();
        List<String> ids = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            bindParameters(ps, parameters);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String id = rs.getString("exercise_id");
                    ids.add(id);
                    names.put(id, rs.getString("name_zh"));
                    englishNames.put(id, rs.getString("name_en"));
                    tracking.put(id, parseTracking(rs.getString("tracking_type")));
                    equipment.put(id, rs.getString("equipment"));
                    patterns.put(id, parsePattern(rs.getString("movement_pattern")));
                    parents.put(id, rs.getString("parent_exercise_id"));
                    sources.put(id, parseSource(rs.getString("source")));
                    licenses.put(id, rs.getString("license"));
                    customFlags.put(id, rs.getInt("custom_flag") != 0);
                    actives.put(id, rs.getInt("active") != 0);
                }
            }
        }
        if (ids.isEmpty()) {
            return List.of();
        }
        Map<String, List<String>> aliases = new HashMap<>();
        Map<String, List<MuscleGroup>> primary = new HashMap<>();
        Map<String, List<MuscleGroup>> secondary = new HashMap<>();
        loadAliases(connection, ids, aliases);
        loadMuscles(connection, ids, primary, secondary);
        List<ExerciseRecord> records = new ArrayList<>(ids.size());
        for (String id : ids) {
            records.add(new ExerciseRecord(id, names.get(id), englishNames.get(id),
                    aliases.getOrDefault(id, List.of()), tracking.get(id), equipment.get(id),
                    patterns.get(id), primary.getOrDefault(id, List.of()),
                    secondary.getOrDefault(id, List.of()), parents.get(id), sources.get(id),
                    licenses.get(id), customFlags.getOrDefault(id, false),
                    actives.getOrDefault(id, true)));
        }
        return records;
    }

    private static void bindParameters(PreparedStatement ps, List<?> parameters)
            throws SQLException {
        if (parameters == null) {
            return;
        }
        for (int i = 0; i < parameters.size(); i++) {
            Object value = parameters.get(i);
            if (value instanceof Integer integer) {
                ps.setInt(i + 1, integer);
            } else {
                ps.setString(i + 1, value == null ? null : String.valueOf(value));
            }
        }
    }

    private static void loadAliases(Connection connection, List<String> ids,
                                    Map<String, List<String>> aliases) throws SQLException {
        String sql = "SELECT exercise_id, alias FROM exercise_alias WHERE exercise_id IN ("
                + placeholders(ids.size()) + ") ORDER BY exercise_id, normalized";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            for (int i = 0; i < ids.size(); i++) {
                ps.setString(i + 1, ids.get(i));
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    aliases.computeIfAbsent(rs.getString(1), ignored -> new ArrayList<>())
                            .add(rs.getString(2));
                }
            }
        }
    }

    private static void loadMuscles(Connection connection, List<String> ids,
                                    Map<String, List<MuscleGroup>> primary,
                                    Map<String, List<MuscleGroup>> secondary) throws SQLException {
        String sql = "SELECT exercise_id, muscle_group, role FROM exercise_muscle"
                + " WHERE exercise_id IN (" + placeholders(ids.size())
                + ") ORDER BY exercise_id, role, muscle_group";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            for (int i = 0; i < ids.size(); i++) {
                ps.setString(i + 1, ids.get(i));
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String id = rs.getString(1);
                    MuscleGroup group = MuscleGroup.valueOf(rs.getString(2));
                    if (MuscleRole.PRIMARY.name().equals(rs.getString(3))) {
                        primary.computeIfAbsent(id, ignored -> new ArrayList<>()).add(group);
                    } else {
                        secondary.computeIfAbsent(id, ignored -> new ArrayList<>()).add(group);
                    }
                }
            }
        }
    }

    private static String placeholders(int count) {
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                builder.append(',');
            }
            builder.append('?');
        }
        return builder.toString();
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

    private static ExerciseSource parseSource(String value) {
        if (value == null) {
            return ExerciseSource.USER;
        }
        try {
            return ExerciseSource.valueOf(value);
        } catch (IllegalArgumentException e) {
            return ExerciseSource.IMPORT;
        }
    }

    private static AliasSource parseAliasSource(String value) {
        if (value == null) {
            return AliasSource.USER;
        }
        try {
            return AliasSource.valueOf(value);
        } catch (IllegalArgumentException e) {
            return AliasSource.IMPORT;
        }
    }

}
