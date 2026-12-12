package application.profile;

import intelligence.JsonText;
import intelligence.nutrition.ActivityLevel;
import intelligence.nutrition.MacroPreference;
import intelligence.nutrition.NutritionAlgorithmVersion;
import intelligence.nutrition.NutritionGoal;
import intelligence.nutrition.NutritionProfile;
import intelligence.nutrition.Sex;
import model.TrainingGoal;
import storage.Database;
import util.SimpleJson;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.Map;

/** Fitness Profile 存储：复用 v8 profile 表，字段写入 preferences_json（不新增 schema）。 */
public final class FitnessProfileStore {

    public static final String EXPERIENCE_BEGINNER = "BEGINNER";
    public static final String EXPERIENCE_INTERMEDIATE = "INTERMEDIATE";
    public static final String EXPERIENCE_ADVANCED = "ADVANCED";

    private FitnessProfileStore() {
    }

    /** 读取默认档案；无行/损坏时返回空档案（不推断）。 */
    public static FitnessProfile load() {
        return load(Database.DEFAULT_PROFILE_ID);
    }

    public static FitnessProfile load(String profileId) {
        String id = normalize(profileId);
        try (Connection connection = Database.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT experience, preferences_json FROM profile WHERE id = ?")) {
            statement.setString(1, id);
            try (ResultSet rs = statement.executeQuery()) {
                if (!rs.next()) {
                    return FitnessProfile.empty();
                }
                String experience = rs.getString("experience");
                String json = rs.getString("preferences_json");
                return parse(experience, json);
            }
        } catch (java.sql.SQLException | RuntimeException failure) {
            util.AppLog.warn("读取 Fitness Profile 失败：" + failure.getMessage());
            return FitnessProfile.empty();
        }
    }

    /** 保存（upsert）；返回是否成功。 */
    public static boolean save(FitnessProfile profile) {
        return save(Database.DEFAULT_PROFILE_ID, profile);
    }

    public static boolean save(String profileId, FitnessProfile profile) {
        if (profile == null) {
            return false;
        }
        String id = normalize(profileId);
        String prefs = toJson(profile);
        String sql = "INSERT INTO profile(id, created_at, timezone, locale, units, experience,"
                + " preferences_json) VALUES (?,?,?,?,?,?,?)"
                + " ON CONFLICT(id) DO UPDATE SET experience=excluded.experience,"
                + " preferences_json=excluded.preferences_json";
        try (Connection connection = Database.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, id);
            statement.setString(2, Instant.now().toString());
            statement.setString(3, java.time.ZoneId.systemDefault().getId());
            statement.setString(4, "zh-CN");
            statement.setString(5, "KG");
            statement.setString(6, profile.experience());
            statement.setString(7, prefs);
            statement.executeUpdate();
            return true;
        } catch (java.sql.SQLException failure) {
            util.AppLog.warn("保存 Fitness Profile 失败：" + failure.getMessage());
            return false;
        }
    }

    private static FitnessProfile parse(String experience, String json) {
        if (json == null || json.isBlank()) {
            return new FitnessProfile(NutritionProfile.empty(), experience, null, Instant.EPOCH);
        }
        Map<String, Object> map = SimpleJson.asObject(SimpleJson.parse(json));
        Integer age = intValue(map.get("ageYears"));
        Double height = doubleValue(map.get("heightCm"));
        Sex sex = enumValue(Sex.class, SimpleJson.string(map, "sex"), Sex.UNSPECIFIED);
        NutritionGoal goal = enumValue(NutritionGoal.class, SimpleJson.string(map, "goal"), null);
        ActivityLevel activity = enumValue(ActivityLevel.class,
                SimpleJson.string(map, "activityLevel"), null);
        MacroPreference macro = enumValue(MacroPreference.class,
                SimpleJson.string(map, "macroPreference"), MacroPreference.BALANCED);
        Integer days = intValue(map.get("daysPerWeek"));
        TrainingGoal trainingGoal = enumValue(TrainingGoal.class,
                SimpleJson.string(map, "trainingGoal"), null);
        NutritionProfile nutrition;
        try {
            nutrition = new NutritionProfile(age, sex, height, goal, activity, macro,
                    boolValue(map.get("pregnantOrBreastfeeding")),
                    boolValue(map.get("medicalCondition")),
                    boolValue(map.get("eatingDisorderRisk")));
        } catch (IllegalArgumentException invalid) {
            nutrition = NutritionProfile.empty();
        }
        return new FitnessProfile(nutrition, experience, days, Instant.EPOCH, trainingGoal);
    }

    private static String toJson(FitnessProfile profile) {
        NutritionProfile n = profile.nutrition();
        return JsonText.object()
                .field("ageYears", n.ageYears() == null ? "null" : String.valueOf(n.ageYears()))
                .string("sex", n.sex() == null ? null : n.sex().name())
                .field("heightCm", JsonText.number(n.heightCm()))
                .string("goal", n.goal() == null ? null : n.goal().name())
                .string("activityLevel", n.activityLevel() == null ? null : n.activityLevel().name())
                .string("macroPreference", n.macroPreference() == null ? null
                        : n.macroPreference().name())
                .string("trainingGoal", profile.trainingGoal() == null ? null
                        : profile.trainingGoal().name())
                .bool("pregnantOrBreastfeeding", n.pregnantOrBreastfeeding())
                .bool("medicalCondition", n.medicalCondition())
                .bool("eatingDisorderRisk", n.eatingDisorderRisk())
                .field("daysPerWeek", profile.daysPerWeek() == null ? "null"
                        : String.valueOf(profile.daysPerWeek()))
                .number("maxAge", NutritionAlgorithmVersion.MAX_AGE_YEARS)
                .build();
    }

    private static String normalize(String profileId) {
        return profileId == null || profileId.isBlank() ? Database.DEFAULT_PROFILE_ID
                : profileId.trim();
    }

    private static Integer intValue(Object value) {
        return value instanceof Number number ? number.intValue() : null;
    }

    private static Double doubleValue(Object value) {
        return value instanceof Number number ? number.doubleValue() : null;
    }

    private static boolean boolValue(Object value) {
        return value instanceof Boolean flag && flag;
    }

    private static <E extends Enum<E>> E enumValue(Class<E> type, String text, E fallback) {
        if (text == null || text.isBlank()) {
            return fallback;
        }
        try {
            return Enum.valueOf(type, text.trim());
        } catch (IllegalArgumentException invalid) {
            return fallback;
        }
    }
}