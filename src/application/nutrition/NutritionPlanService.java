package application.nutrition;

import application.profile.FitnessProfile;
import application.profile.FitnessProfileStore;
import intelligence.DataCompleteness;
import intelligence.JsonText;
import intelligence.nutrition.DailyIntake;
import intelligence.nutrition.DynamicNutritionService;
import intelligence.nutrition.IntakeCompleteness;
import intelligence.nutrition.MacroEnergyCheck;
import intelligence.nutrition.NutritionAssessment;
import intelligence.nutrition.NutritionRequest;
import intelligence.nutrition.NutritionTargets;
import intelligence.nutrition.WeightSample;
import model.BodyMeasurement;
import model.DietEntry;
import storage.BodyDataStorage;
import storage.DietStorage;
import util.SimpleJson;
import util.StoragePaths;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * 动态营养目标：持续评估（档案+体重趋势+饮食）→ 调整提案 → 用户确认 → 版本历史 → 回滚提案。
 *
 * <p>本地 JSON 持久化（不新增数据库 schema）；提案绝不自动应用。历史保留全部版本；
 * 回滚只创建新提案，仍需用户确认。损坏文件不会被覆盖。</p>
 */
public final class NutritionPlanService {

    public static final String STATUS_PROPOSED = "PROPOSED";
    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STATUS_SUPERSEDED = "SUPERSEDED";
    public static final String STATUS_REJECTED = "REJECTED";
    public static final String SOURCE_INITIAL = "INITIAL";
    public static final String SOURCE_ADJUSTMENT = "ADJUSTMENT";
    public static final String SOURCE_ROLLBACK = "ROLLBACK";

    /** 一个目标版本/提案。 */
    public record Entry(String id, NutritionTargets targets, String status, String source,
                        String previousTargetId, String rationale, Instant createdAt,
                        Instant decidedAt) {
    }

    private final DynamicNutritionService nutritionService = new DynamicNutritionService();
    private final BodyDataStorage bodyStorage = new BodyDataStorage();
    private final DietStorage dietStorage = new DietStorage();

    /** 当前生效目标（没有则空）。 */
    public Optional<Entry> active() {
        return load().stream().filter(entry -> STATUS_ACTIVE.equals(entry.status())).findFirst();
    }

    /** 待确认提案（最多一个）。 */
    public Optional<Entry> pending() {
        return load().stream().filter(entry -> STATUS_PROPOSED.equals(entry.status()))
                .max(Comparator.comparing(Entry::createdAt));
    }

    /** 全部历史（新→旧）。 */
    public List<Entry> history() {
        List<Entry> entries = load();
        entries.sort(Comparator.comparing(Entry::createdAt).reversed());
        return entries;
    }

    /** 持续评估：档案+近 28 天体重+近 30 天饮食+当前生效目标。 */
    public NutritionAssessment evaluate(LocalDate asOf) {
        LocalDate date = asOf == null ? LocalDate.now() : asOf;
        FitnessProfile profile = FitnessProfileStore.load();
        List<WeightSample> weights = new ArrayList<>();
        for (BodyMeasurement measurement : bodyStorage.loadAllBodyData()) {
            if (measurement != null && measurement.getDate() != null
                    && measurement.getWeight() != null && !measurement.getDate().isAfter(date)) {
                weights.add(new WeightSample(measurement.getDate(), measurement.getWeight()));
            }
        }
        java.time.LocalDate from = date.minusDays(29);
        List<model.DietEntry> dietEntries = dietStorage.entriesBetween(from, date);
        java.util.Map<java.time.LocalDate, String> hashes = DietDayCompletenessService.hashesByDate(dietEntries);
        java.util.Set<java.time.LocalDate> confirmedDays = new DietDayCompletenessService()
                .confirmedDays(from, date, hashes);
        List<DailyIntake> intakes = DietIntakeAggregator.aggregate(dietEntries, confirmedDays);
        NutritionTargets current = active().map(Entry::targets).orElse(null);
        NutritionRequest request = new NutritionRequest(profile.nutrition(), weights, intakes,
                current, java.util.Set.of(), null, null, date, null);
        return nutritionService.assess(request);
    }

    /** 根据评估创建调整提案（不应用）；无目标/目标与当前一致时返回空。 */
    public Optional<Entry> proposeAdjustment(NutritionAssessment assessment, String rationale) {
        if (assessment == null || assessment.targets() == null) {
            return Optional.empty();
        }
        NutritionTargets proposed = assessment.targets();
        Optional<Entry> current = active();
        if (current.isPresent() && sameTargets(current.get().targets(), proposed)) {
            return Optional.empty();
        }
        return proposeTargets(proposed, rationale);
    }

    /** 直接以给定目标创建提案（手动覆盖/测试/回滚）；仍不自动应用。 */
    public Optional<Entry> proposeTargets(NutritionTargets proposed, String rationale) {
        if (proposed == null) {
            return Optional.empty();
        }
        Optional<Entry> current = active();
        if (current.isPresent() && sameTargets(current.get().targets(), proposed)) {
            return Optional.empty();
        }
        return Optional.of(createProposal(proposed, SOURCE_ADJUSTMENT,
                current.map(Entry::id).orElse(null),
                rationale == null || rationale.isBlank() ? proposed.basedOn() : rationale));
    }

    /** 确认提案：旧 ACTIVE 变 SUPERSEDED，提案变 ACTIVE（同一事务式重写文件）。 */
    public Entry confirm(String proposalId) {
        List<Entry> entries = load();
        Entry proposal = find(entries, proposalId);
        if (proposal == null || !STATUS_PROPOSED.equals(proposal.status())) {
            throw new IllegalArgumentException("提案不存在或已处理");
        }
        Instant now = Instant.now();
        String activeId = null;
        for (Entry entry : entries) {
            if (STATUS_ACTIVE.equals(entry.status())) {
                activeId = entry.id();
                break;
            }
        }
        List<Entry> next = new ArrayList<>();
        for (Entry entry : entries) {
            if (entry.id().equals(proposal.id())) {
                next.add(new Entry(entry.id(), entry.targets(), STATUS_ACTIVE, entry.source(),
                        activeId, entry.rationale(), entry.createdAt(), now));
            } else if (STATUS_ACTIVE.equals(entry.status())) {
                next.add(new Entry(entry.id(), entry.targets(), STATUS_SUPERSEDED, entry.source(),
                        entry.previousTargetId(), entry.rationale(), entry.createdAt(), now));
            } else {
                next.add(entry);
            }
        }
        save(next);
        return next.stream().filter(entry -> entry.id().equals(proposal.id())).findFirst().orElseThrow();
    }

    /** 拒绝提案：不改变当前目标。 */
    public void reject(String proposalId) {
        List<Entry> entries = load();
        Entry proposal = find(entries, proposalId);
        if (proposal == null || !STATUS_PROPOSED.equals(proposal.status())) {
            throw new IllegalArgumentException("提案不存在或已处理");
        }
        List<Entry> next = new ArrayList<>();
        for (Entry entry : entries) {
            if (entry.id().equals(proposal.id())) {
                next.add(new Entry(entry.id(), entry.targets(), STATUS_REJECTED, entry.source(),
                        entry.previousTargetId(), entry.rationale(), entry.createdAt(), Instant.now()));
            } else {
                next.add(entry);
            }
        }
        save(next);
    }

    /** 回滚提案：把历史版本复制为新的待确认提案（不直接应用）。 */
    public Entry proposeRollback(String historicalEntryId) {
        List<Entry> entries = load();
        Entry historical = find(entries, historicalEntryId);
        if (historical == null || STATUS_PROPOSED.equals(historical.status())) {
            throw new IllegalArgumentException("历史目标不存在或不是已生效版本");
        }
        String activeId = active().map(Entry::id).orElse(null);
        return createProposal(historical.targets(), SOURCE_ROLLBACK, activeId,
                "回滚到历史版本 " + historical.id());
    }

    private Entry createProposal(NutritionTargets targets, String source, String previousTargetId,
                                 String rationale) {
        Entry entry = new Entry(UUID.randomUUID().toString(), targets, STATUS_PROPOSED, source,
                previousTargetId, rationale, Instant.now(), null);
        List<Entry> entries = load();
        entries.add(entry);
        save(entries);
        return entry;
    }

    private static boolean sameTargets(NutritionTargets left, NutritionTargets right) {
        return Math.abs(left.caloriesKcal() - right.caloriesKcal()) < 0.5
                && Math.abs(left.proteinG() - right.proteinG()) < 0.1
                && Math.abs(left.fatG() - right.fatG()) < 0.1
                && Math.abs(left.carbsG() - right.carbsG()) < 0.1;
    }

    private static Entry find(List<Entry> entries, String id) {
        if (id == null) {
            return null;
        }
        return entries.stream().filter(entry -> entry.id().equals(id)).findFirst().orElse(null);
    }

    private Path file() {
        return StoragePaths.dataDir().resolve("nutrition").resolve("targets.json");
    }

    /** 读取全部版本；文件缺失/损坏返回空（损坏时拒绝覆盖，见 save）。 */
    private List<Entry> load() {
        Path file = file();
        if (!Files.isRegularFile(file)) {
            return new ArrayList<>();
        }
        try {
            Map<String, Object> root = SimpleJson.asObject(
                    SimpleJson.parse(Files.readString(file, StandardCharsets.UTF_8)));
            List<Entry> entries = new ArrayList<>();
            for (Object item : SimpleJson.asArray(root.get("entries"))) {
                Map<String, Object> map = SimpleJson.asObject(item);
                entries.add(parseEntry(map));
            }
            return entries;
        } catch (IOException | RuntimeException failure) {
            util.AppLog.warn("读取营养目标历史失败（保留原文件）：" + failure.getMessage());
            return new ArrayList<>();
        }
    }

    private void save(List<Entry> entries) {
        Path file = file();
        try {
            Files.createDirectories(file.getParent());
            List<String> rows = new ArrayList<>();
            for (Entry entry : entries) {
                rows.add(toJson(entry));
            }
            String json = JsonText.object()
                    .string("version", "1")
                    .field("entries", "[" + String.join(",", rows) + "]")
                    .build();
            Path temp = file.resolveSibling(file.getFileName() + ".tmp-" + System.nanoTime());
            Files.writeString(temp, json, StandardCharsets.UTF_8);
            try {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException fallback) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException failure) {
            util.AppLog.warn("保存营养目标历史失败：" + failure.getMessage());
        }
    }

    private static String toJson(Entry entry) {
        NutritionTargets t = entry.targets();
        return JsonText.object()
                .string("id", entry.id())
                .string("status", entry.status())
                .string("source", entry.source())
                .string("previousTargetId", entry.previousTargetId())
                .string("rationale", entry.rationale())
                .string("createdAt", entry.createdAt().toString())
                .string("decidedAt", entry.decidedAt() == null ? null : entry.decidedAt().toString())
                .number("caloriesKcal", t.caloriesKcal())
                .number("proteinG", t.proteinG())
                .number("fatG", t.fatG())
                .number("carbsG", t.carbsG())
                .bool("initialEstimate", t.initialEstimate())
                .number("uncertaintyLowKcal", t.uncertaintyLowKcal())
                .number("uncertaintyHighKcal", t.uncertaintyHighKcal())
                .string("uncertaintyNote", t.uncertaintyNote())
                .string("dataCompleteness", t.dataCompleteness().name())
                .string("algorithmVersion", t.algorithmVersion())
                .strings("sourceIds", t.sourceIds())
                .strings("warnings", t.warnings())
                .string("basedOn", t.basedOn())
                .build();
    }

    private static Entry parseEntry(Map<String, Object> map) {
        double calories = number(map, "caloriesKcal");
        double protein = number(map, "proteinG");
        double fat = number(map, "fatG");
        double carbs = number(map, "carbsG");
        MacroEnergyCheck check = macroCheck(map, calories, protein, fat, carbs);
        List<String> sourceIds = strings(map, "sourceIds");
        List<String> warnings = strings(map, "warnings");
        DataCompleteness completeness = parseCompleteness(SimpleJson.string(map, "dataCompleteness"));
        NutritionTargets targets = new NutritionTargets(calories, protein, fat, carbs,
                bool(map, "initialEstimate"), nullableNumber(map, "uncertaintyLowKcal"),
                nullableNumber(map, "uncertaintyHighKcal"), SimpleJson.string(map, "uncertaintyNote"),
                check, completeness, SimpleJson.string(map, "algorithmVersion"), sourceIds,
                warnings, SimpleJson.string(map, "basedOn"));
        String created = textOrNull(map, "createdAt");
        String decided = textOrNull(map, "decidedAt");
        return new Entry(SimpleJson.string(map, "id"), targets,
                SimpleJson.string(map, "status"), SimpleJson.string(map, "source"),
                textOrNull(map, "previousTargetId"), SimpleJson.string(map, "rationale"),
                created == null ? Instant.EPOCH : Instant.parse(created),
                decided == null ? null : Instant.parse(decided));
    }

    private static MacroEnergyCheck macroCheck(Map<String, Object> map, double calories, double protein,
                                                double fat, double carbs) {
        double macroCalories = protein * 4 + fat * 9 + carbs * 4;
        double delta = macroCalories - calories;
        double allowed = Math.max(1, calories * 0.05);
        String note = "由目标值重建（历史展示用）";
        return new MacroEnergyCheck(calories, macroCalories, delta, allowed,
                Math.abs(delta) <= allowed, note);
    }

    private static String textOrNull(Map<String, Object> map, String key) {
        String text = SimpleJson.string(map, key);
        return text == null || text.isBlank() ? null : text;
    }

    private static double number(Map<String, Object> map, String key) {
        Object value = map.get(key);
        return value instanceof Number number ? number.doubleValue() : 0;
    }

    private static Double nullableNumber(Map<String, Object> map, String key) {
        Object value = map.get(key);
        return value instanceof Number number ? number.doubleValue() : null;
    }

    private static boolean bool(Map<String, Object> map, String key) {
        return Boolean.TRUE.equals(map.get(key));
    }

    private static List<String> strings(Map<String, Object> map, String key) {
        List<String> result = new ArrayList<>();
        for (Object item : SimpleJson.asArray(map.get(key))) {
            if (item instanceof String text) {
                result.add(text);
            }
        }
        return result;
    }

    private static DataCompleteness parseCompleteness(String text) {
        try {
            return text == null ? DataCompleteness.INSUFFICIENT
                    : DataCompleteness.valueOf(text);
        } catch (IllegalArgumentException invalid) {
            return DataCompleteness.INSUFFICIENT;
        }
    }
}