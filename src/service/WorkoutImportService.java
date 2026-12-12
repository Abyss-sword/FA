package service;

import model.Exercise;
import model.ExerciseType;
import model.MuscleGroup;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import storage.TrainingSessionStorage;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 第三方训练数据导入：支持 Strong / Hevy 导出的 CSV。
 *
 * <p>识别表头后按日期分组，每个「文件内容 + 日期」对应一个独立的导入会话：
 * clientId = {@code "import-" + SHA-256(文件字节) + "-" + 日期}，经
 * {@link TrainingSessionStorage#saveSessionIdempotent(TrainingPlan, TrainingSession)} 幂等持久化。
 * 写入定位只依赖这个确定性身份，<strong>不按日期读取或合并任何已有会话</strong>，
 * 因此同日的专业干预会话（{@code sourceWorkoutUuid} 非空）与普通自由会话都不会被导入数据污染；
 * 同一文件同一天重复导入也不会新增重复会话或重复记录。导入会话不伪造来源：
 * title 为空字符串，{@code sourceWorkoutUuid} / {@code sourcePrescriptionRevision} /
 * {@code sourcePlannedDate} 均保持默认空值。未知动作按名称推断肌群。</p>
 */
public final class WorkoutImportService {

    /**
     * 导入结果计数。
     *
     * @param sessions 本次文件中按日期分组的处理数（不是新增会话数；重复导入仍按分组计数）
     * @param records  文件中解析出的有效训练组数（每条有效 CSV 行计 1 组）
     * @param skipped  被跳过的行数（日期/动作缺失、日期解析失败、重量/次数非法等）
     */
    public record ImportResult(int sessions, int records, int skipped) {
    }

    private WorkoutImportService() {
    }

    public static ImportResult importCsv(TrainingPlan plan, File file) throws IOException {
        return importCsv(plan, file, true);
    }

    static ImportResult importCsv(TrainingPlan plan, File file, boolean persist) throws IOException {
        // 文件只读一次字节：既用于解析行文本，也用于生成与内容绑定的确定性 clientId。
        byte[] content = Files.readAllBytes(file.toPath());
        List<String> lines = splitLines(content);
        if (lines.isEmpty()) {
            throw new IOException("empty csv");
        }
        int headerIndex = 0;
        while (headerIndex < lines.size() && lines.get(headerIndex).isBlank()) {
            headerIndex++;
        }
        if (headerIndex >= lines.size()) {
            throw new IOException("empty csv");
        }
        String header = lines.get(headerIndex).toLowerCase(Locale.ROOT);
        boolean strong = header.contains("workout name") && header.contains("exercise name");
        boolean hevy = header.contains("exercise_title") || header.contains("exercise title");
        if (!strong && !hevy) {
            throw new IOException("unsupported csv format");
        }
        Map<String, Integer> columns = columns(header);
        Map<LocalDate, Map<String, List<TrainingSet>>> grouped = new LinkedHashMap<>();
        Map<String, Exercise> exercises = new LinkedHashMap<>();
        int skipped = 0;
        int recordCount = 0;
        for (int i = headerIndex + 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.isBlank()) {
                continue;
            }
            String[] parts = split(line);
            try {
                String rawDate = value(parts, columns, "date", "start_time");
                String exerciseName = value(parts, columns, "exercise name", "exercise_title");
                if (rawDate.isBlank() || exerciseName.isBlank()) {
                    skipped++;
                    continue;
                }
                LocalDate date = parseDate(rawDate);
                double weight = parseNumber(value(parts, columns, "weight", "weight_kg"));
                int reps = (int) Math.round(parseNumber(value(parts, columns, "reps")));
                if (weight < 0 || reps <= 0) {
                    skipped++;
                    continue;
                }
                double rpe = columns.containsKey("rpe")
                        ? parseNumber(value(parts, columns, "rpe")) : 8.0;
                String name = exerciseName.trim();
                exercises.computeIfAbsent(name, key -> {
                    Exercise existing = findExercise(plan, key);
                    if (existing != null) {
                        return existing;
                    }
                    Exercise created = new Exercise(key, inferGroup(key), inferType(key));
                    plan.addExercise(created);
                    return created;
                });
                grouped.computeIfAbsent(date, key -> new LinkedHashMap<>())
                        .computeIfAbsent(name, key -> new ArrayList<>())
                        .add(new TrainingSet(weight, reps));
                recordCount++;
            } catch (RuntimeException ex) {
                skipped++;
            }
        }

        String clientIdPrefix = "import-" + sha256Hex(content) + "-";
        int sessionCount = 0;
        for (Map.Entry<LocalDate, Map<String, List<TrainingSet>>> entry : grouped.entrySet()) {
            // 会话身份只由「文件内容 + 日期」决定，绝不按日期查找或合并已有会话。
            String clientId = clientIdPrefix + entry.getKey();
            TrainingSession session = plan.findSessionByClientId(clientId);
            if (session == null) {
                session = new TrainingSession(entry.getKey());
                session.setClientId(clientId);
                // 导入会话不伪造来源：title 保持空字符串，source* 保持默认空值。
                for (Map.Entry<String, List<TrainingSet>> exerciseEntry : entry.getValue().entrySet()) {
                    session.addRecord(new TrainingRecord(exercises.get(exerciseEntry.getKey()),
                            exerciseEntry.getValue(), 8.0, 0.0));
                }
                plan.addSession(session);
            }
            if (persist) {
                // 幂等落库：同一 clientId 已存在时直接复用，不新增会话/记录。
                new TrainingSessionStorage().saveSessionIdempotent(plan, session);
            }
            sessionCount++;
        }
        return new ImportResult(sessionCount, recordCount, skipped);
    }

    /** 一次解码并切行（与 Files.readAllLines 的 \n / \r / \r\n 规则一致），避免重复读取文件。 */
    private static List<String> splitLines(byte[] content) {
        String text = new String(content, StandardCharsets.UTF_8);
        List<String> lines = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n' || c == '\r') {
                lines.add(text.substring(start, i));
                if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                    i++;
                }
                start = i + 1;
            }
        }
        lines.add(text.substring(start));
        return lines;
    }

    /** 文件内容 SHA-256（小写十六进制），用于生成同文件同日期稳定的导入身份。 */
    private static String sha256Hex(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 摘要算法不可用", e);
        }
    }

    private static Map<String, Integer> columns(String header) {
        Map<String, Integer> map = new LinkedHashMap<>();
        String[] parts = header.split(",");
        for (int i = 0; i < parts.length; i++) {
            map.put(parts[i].trim().replace("\"", ""), i);
        }
        return map;
    }

    private static String value(String[] parts, Map<String, Integer> columns, String... names) {
        for (String name : names) {
            Integer index = columns.get(name);
            if (index != null && index < parts.length) {
                return parts[index].trim().replace("\"", "");
            }
        }
        return "";
    }

    private static String[] split(String line) {
        List<String> result = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean quoted = false;
        for (char c : line.toCharArray()) {
            if (c == '"') {
                quoted = !quoted;
            } else if (c == ',' && !quoted) {
                result.add(current.toString());
                current.setLength(0);
            } else {
                current.append(c);
            }
        }
        result.add(current.toString());
        return result.toArray(new String[0]);
    }

    private static LocalDate parseDate(String raw) {
        String text = raw.trim();
        try {
            return LocalDate.parse(text.length() > 10 ? text.substring(0, 10) : text);
        } catch (DateTimeParseException e) {
            try {
                return LocalDateTime.parse(text.replace(' ', 'T')).toLocalDate();
            } catch (DateTimeParseException ex) {
                throw new IllegalArgumentException("bad date: " + raw);
            }
        }
    }

    private static double parseNumber(String raw) {
        String cleaned = raw.replaceAll("[^0-9.\\-]", "");
        return cleaned.isEmpty() ? 0 : Double.parseDouble(cleaned);
    }

    private static Exercise findExercise(TrainingPlan plan, String name) {
        for (Exercise exercise : plan.getExercises()) {
            if (exercise.getName().equalsIgnoreCase(name)) {
                return exercise;
            }
        }
        return null;
    }

    private static MuscleGroup inferGroup(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        Set<String> legs = new LinkedHashSet<>(List.of("squat", "leg", "深蹲", "腿", "硬拉", "deadlift", "calf", "提踵"));
        Set<String> chest = new LinkedHashSet<>(List.of("bench", "chest", "卧推", "胸", "push-up", "俯卧撑", "fly", "夹胸"));
        Set<String> back = new LinkedHashSet<>(List.of("row", "pull", "划船", "下拉", "引体", "背", "face pull", "硬拉"));
        Set<String> shoulders = new LinkedHashSet<>(List.of("press", "shoulder", "推举", "肩", "lateral", "平举", "面拉"));
        Set<String> arms = new LinkedHashSet<>(List.of("curl", "弯举", "triceps", "臂屈伸", "下压", "hammer"));
        Set<String> core = new LinkedHashSet<>(List.of("crunch", "plank", "卷腹", "平板", "leg raise", "抬腿"));
        if (containsAny(lower, legs)) {
            return MuscleGroup.LEGS;
        }
        if (containsAny(lower, chest)) {
            return MuscleGroup.CHEST;
        }
        if (containsAny(lower, back)) {
            return MuscleGroup.BACK;
        }
        if (containsAny(lower, shoulders)) {
            return MuscleGroup.SHOULDERS;
        }
        if (containsAny(lower, arms)) {
            return MuscleGroup.ARMS;
        }
        if (containsAny(lower, core)) {
            return MuscleGroup.CORE;
        }
        return MuscleGroup.OTHERS;
    }

    private static boolean containsAny(String text, Set<String> keywords) {
        for (String keyword : keywords) {
            if (text.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    private static ExerciseType inferType(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.contains("俯卧撑") || lower.contains("push-up") || lower.contains("引体")
                || lower.contains("pull-up") || lower.contains("卷腹") || lower.contains("平板")
                || lower.contains("plank") || lower.contains("crunch")) {
            return ExerciseType.BODYWEIGHT;
        }
        return ExerciseType.WEIGHTED;
    }
}
