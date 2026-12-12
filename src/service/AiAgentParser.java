package service;

import util.SimpleJson;

import java.time.LocalDate;
import java.util.ArrayList;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 解析 AI 回复中的操作指令：回复末尾的 ```json { "actions": [...] } ``` 代码块。
 * 解析失败时不影响正常对话，只是不执行动作。
 */
public final class AiAgentParser {

    public record Action(String type, Map<String, Object> data) {
    }

    public record ParsedReply(String text, List<Action> actions) {
        public boolean hasActions() {
            return !actions.isEmpty();
        }
    }

    private AiAgentParser() {
    }

    public static ParsedReply parse(String reply) {
        if (reply == null || reply.isBlank()) {
            return new ParsedReply("", List.of());
        }
        String text = reply;
        List<Action> actions = new ArrayList<>();

        int fenceStart = reply.indexOf("```json");
        int fenceEnd = -1;
        if (fenceStart >= 0) {
            fenceEnd = reply.indexOf("```", fenceStart + 7);
        } else {
            fenceStart = reply.indexOf("```");
            if (fenceStart >= 0) {
                fenceEnd = reply.indexOf("```", fenceStart + 3);
            }
        }
        if (fenceStart >= 0 && fenceEnd > fenceStart) {
            String block = reply.substring(fenceStart, fenceEnd + 3);
            String json = reply.substring(fenceStart + (reply.startsWith("```json", fenceStart) ? 7 : 3), fenceEnd);
            actions.addAll(parseActions(json));
            text = reply.replace(block, "").trim();
        } else {
            // 没有代码块时，尝试寻找末尾的 {"actions":[...]} 原始对象
            int marker = reply.indexOf("{\"actions\"");
            if (marker < 0) {
                marker = reply.indexOf("{ \"actions\"");
            }
            if (marker >= 0) {
                int depth = 0;
                int end = -1;
                for (int i = marker; i < reply.length(); i++) {
                    char c = reply.charAt(i);
                    if (c == '{') {
                        depth++;
                    } else if (c == '}') {
                        depth--;
                        if (depth == 0) {
                            end = i;
                            break;
                        }
                    }
                }
                if (end > marker) {
                    actions.addAll(parseActions(reply.substring(marker, end + 1)));
                    text = (reply.substring(0, marker) + reply.substring(end + 1)).trim();
                }
            }
        }
        return new ParsedReply(text, actions);
    }

    private static List<Action> parseActions(String json) {
        List<Action> actions = new ArrayList<>();
        try {
            Map<String, Object> root = SimpleJson.asObject(SimpleJson.parse(json.trim()));
            for (Object item : SimpleJson.asArray(root.get("actions"))) {
                Map<String, Object> data = SimpleJson.asObject(item);
                String type = SimpleJson.string(data, "type");
                if (!type.isBlank()) {
                    actions.add(new Action(type, data));
                }
            }
        } catch (IllegalArgumentException ignored) {
            // 模型偶尔会输出不合法 JSON，忽略即可
        }
        return actions;
    }

    /** 解析 create_week_plan 的 plan 数组为日程；缺日期时从 start_date 起按天顺延。 */
    public static List<PlannedWorkoutStore.PlannedWorkout> parsePlan(Map<String, Object> data) {
        List<PlannedWorkoutStore.PlannedWorkout> workouts = new ArrayList<>();
        List<Object> days = SimpleJson.asArray(data.get("plan"));
        if (days.isEmpty()) {
            return workouts;
        }
        LocalDate start = parseDate(text(data, "start_date"));
        if (start == null) {
            start = LocalDate.now().plusDays(1);
        }
        int index = 0;
        for (Object item : days) {
            Map<String, Object> day = SimpleJson.asObject(item);
            LocalDate date = parseDate(text(day, "date"));
            if (date == null) {
                date = start.plusDays(index);
            }
            List<PlannedWorkoutStore.PlannedExercise> exercises = new ArrayList<>();
            for (Object exerciseItem : SimpleJson.asArray(day.get("exercises"))) {
                Map<String, Object> exercise = SimpleJson.asObject(exerciseItem);
                String name = text(exercise, "name").trim();
                if (name.isEmpty()) {
                    continue;
                }
                exercises.add(new PlannedWorkoutStore.PlannedExercise(name,
                        (int) Math.round(number(exercise, "sets", 3)),
                        (int) Math.round(number(exercise, "reps", 8)),
                        number(exercise, "rpe", 8),
                        Math.max(0, number(exercise, "weight", 0))));
            }
            if (!exercises.isEmpty()) {
                workouts.add(new PlannedWorkoutStore.PlannedWorkout(date, text(day, "focus"), exercises));
            }
            index++;
        }
        return workouts;
    }

    private static LocalDate parseDate(String value) {
        try {
            return value == null || value.isBlank() ? null : LocalDate.parse(value.trim());
        } catch (RuntimeException ex) {
            return null;
        }
    }

    public static String text(Map<String, Object> data, String key) {
        return SimpleJson.string(data, key);
    }

    public static double number(Map<String, Object> data, String key, double fallback) {
        return SimpleJson.number(data, key, fallback);
    }
}
