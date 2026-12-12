package ui.agent;

import model.DietEntry;
import model.TrainingPlan;
import model.TrainingRecord;
import model.TrainingSession;
import model.TrainingSet;
import service.AiAgentParser;
import service.DietPlanStore;
import service.PlannedWorkoutStore;
import storage.DietStorage;
import storage.TrainingSessionStorage;
import ui.AiAgentHandler;
import util.SimpleJson;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * 旧 AI「APP ACTIONS」兼容桥：把模型回答里的动作块转成**用户确认后**才执行的应用操作。
 *
 * <p>只允许 5 个旧动作类型；任何写操作都必须在 UI 明确确认后执行，且不绕过本地存储校验。
 * 每个写操作返回带前置条件的 {@link LegacyChangeSet.Change}，撤销时若用户已修改/删除则记冲突，不静默覆盖。</p>
 */
public final class LegacyActionBridge {

    public static final List<String> ALLOWED_TYPES = List.of("create_week_plan", "record_diet",
            "plan_diet", "record_training", "open_feature");

    private LegacyActionBridge() {
    }

    /** 解析回答中的动作块；只返回允许类型，未知动作丢弃。 */
    public static List<AiAgentParser.Action> actions(String answer) {
        if (answer == null || answer.isBlank()) {
            return List.of();
        }
        List<AiAgentParser.Action> result = new ArrayList<>();
        for (AiAgentParser.Action action : AiAgentParser.parse(answer).actions()) {
            if (action != null && ALLOWED_TYPES.contains(action.type())) {
                result.add(action);
            }
        }
        return result;
    }

    /** 人类可读的动作描述（确认前展示；不执行）。 */
    public static String describe(AiAgentParser.Action action) {
        if (action == null) {
            return "";
        }
        Map<String, Object> data = action.data();
        return switch (action.type()) {
            case "create_week_plan" -> "安排训练计划：" + text(data, "goal") + " / "
                    + Math.round(number(data, "days", 3)) + " 天";
            case "record_diet" -> "记录饮食：" + text(data, "date") + " " + text(data, "food");
            case "plan_diet" -> "安排饮食：" + text(data, "date") + " " + text(data, "meal")
                    + " " + text(data, "food");
            case "record_training" -> "记录训练：" + text(data, "date") + " "
                    + text(data, "exercise");
            case "open_feature" -> "打开页面：" + text(data, "feature");
            default -> action.type();
        };
    }

    /** 执行结果：用户可见消息、兼容 undo Runnable、结构化 Change。 */
    public record ExecutionResult(String message, Runnable undo, LegacyChangeSet.Change change) {
        public ExecutionResult(String message, Runnable undo) {
            this(message, undo, null);
        }
    }

    /** 兼容调用：只返回消息。 */
    public static String execute(AiAgentParser.Action action, AiAgentHandler handler,
                                 TrainingPlan plan) {
        return executeWithUndo(action, handler, plan).message();
    }

    /** 执行一个已确认的动作并捕获带 revision/前置条件的撤销变更。 */
    public static ExecutionResult executeWithUndo(AiAgentParser.Action action, AiAgentHandler handler,
                                                  TrainingPlan plan) {
        if (action == null || handler == null || !ALLOWED_TYPES.contains(action.type())) {
            return new ExecutionResult("拒绝执行未知或不允许的操作", () -> { });
        }
        Map<String, Object> data = action.data();
        return switch (action.type()) {
            case "create_week_plan" -> {
                List<PlannedWorkoutStore.PlannedWorkout> previous = plan == null ? List.of()
                        : PlannedWorkoutStore.load(plan);
                String message = handler.createWeekPlan(text(data, "goal"),
                        (int) Math.round(number(data, "days", 3)), text(data, "experience"),
                        parseDate(text(data, "start_date")), AiAgentParser.parsePlan(data));
                List<PlannedWorkoutStore.PlannedWorkout> after = plan == null ? List.of()
                        : PlannedWorkoutStore.load(plan);
                Runnable undo = () -> {
                    if (plan != null) {
                        PlannedWorkoutStore.save(plan.getName(), previous);
                    }
                };
                BooleanSupplier safe = () -> plan != null && PlannedWorkoutStore.load(plan).equals(after);
                yield new ExecutionResult(message, undo, new LegacyChangeSet.Change("schedule",
                        "训练日程", undo, safe));
            }
            case "record_diet" -> {
                LocalDate date = parseDate(text(data, "date"));
                java.util.Set<Long> before = new java.util.HashSet<>();
                for (DietEntry entry : new DietStorage().entriesOn(date)) {
                    before.add(entry.id());
                }
                String message = handler.recordDiet(date, text(data, "food"),
                        number(data, "calories", 0), number(data, "protein", 0),
                        number(data, "carbs", 0), number(data, "fat", 0));
                DietEntry created = null;
                for (DietEntry entry : new DietStorage().entriesOn(date)) {
                    if (!before.contains(entry.id())) {
                        created = entry;
                        break;
                    }
                }
                DietEntry after = created;
                Runnable undo = () -> {
                    if (after != null) {
                        new DietStorage().deleteEntry(after.id());
                    }
                };
                BooleanSupplier safe = () -> after != null && new DietStorage().entriesOn(date).contains(after);
                yield new ExecutionResult(message, undo, new LegacyChangeSet.Change("diet",
                        "饮食记录 " + text(data, "food"), undo, safe));
            }
            case "plan_diet" -> {
                LocalDate date = parseDate(text(data, "date"));
                java.util.Set<Long> before = new java.util.HashSet<>();
                for (DietPlanStore.PlannedMeal meal : DietPlanStore.entriesBetween(date, date)) {
                    before.add(meal.id());
                }
                String message = handler.planDiet(date, text(data, "meal"), text(data, "food"),
                        number(data, "calories", 0), number(data, "protein", 0),
                        number(data, "carbs", 0), number(data, "fat", 0));
                DietPlanStore.PlannedMeal created = null;
                for (DietPlanStore.PlannedMeal meal : DietPlanStore.entriesBetween(date, date)) {
                    if (!before.contains(meal.id())) {
                        created = meal;
                        break;
                    }
                }
                DietPlanStore.PlannedMeal after = created;
                Runnable undo = () -> {
                    if (after != null) {
                        DietPlanStore.delete(after.id());
                    }
                };
                BooleanSupplier safe = () -> after != null
                        && DietPlanStore.entriesBetween(date, date).contains(after);
                yield new ExecutionResult(message, undo, new LegacyChangeSet.Change("diet_plan",
                        "饮食安排 " + text(data, "food"), undo, safe));
            }
            case "record_training" -> {
                List<TrainingSet> sets = new ArrayList<>();
                for (Object item : SimpleJson.asArray(data.get("sets"))) {
                    Map<String, Object> set = SimpleJson.asObject(item);
                    sets.add(new TrainingSet(SimpleJson.number(set, "weight", 0),
                            (int) Math.round(SimpleJson.number(set, "reps", 0))));
                }
                LocalDate date = parseDate(text(data, "date"));
                String exercise = text(data, "exercise");
                // 快照全部同日会话的记录身份：日期不是会话身份，新记录可能落在任意一条会话上。
                java.util.Set<TrainingRecord> beforeRecords = java.util.Collections.newSetFromMap(
                        new java.util.IdentityHashMap<>());
                if (plan != null) {
                    for (TrainingSession sessionBefore : plan.getSessionsByDate(date)) {
                        beforeRecords.addAll(sessionBefore.getRecords());
                    }
                }
                // 未知 RPE 保持未记录（0），不默认填 8。
                String message = handler.recordTraining(date, exercise, sets,
                        number(data, "rpe", 0));
                TrainingSession changedSession = null;
                TrainingRecord created = null;
                if (plan != null) {
                    searchSession:
                    for (TrainingSession sessionAfter : plan.getSessionsByDate(date)) {
                        for (TrainingRecord record : sessionAfter.getRecords()) {
                            if (!beforeRecords.contains(record)) {
                                changedSession = sessionAfter;
                                created = record;
                                break searchSession;
                            }
                        }
                    }
                }
                // 捕获实际创建所在会话/记录：撤销与前置条件都不再按日期重新查找。
                final TrainingSession capturedSession = changedSession;
                final TrainingRecord after = created;
                List<Integer> revisionsAfter = after == null ? List.of()
                        : after.getSets().stream().map(TrainingSet::getRevision).toList();
                Runnable undo = () -> {
                    if (plan == null || capturedSession == null || after == null
                            || !capturedSession.getRecords().contains(after)) {
                        return;
                    }
                    capturedSession.removeRecord(after);
                    if (capturedSession.isEmpty()) {
                        plan.removeSession(capturedSession);
                        new TrainingSessionStorage().deleteSession(plan, capturedSession);
                    } else {
                        new TrainingSessionStorage()
                                .updateSessionByIdentity(plan, capturedSession, capturedSession);
                    }
                };
                BooleanSupplier safe = () -> {
                    if (plan == null || capturedSession == null || after == null
                            || !plan.getSessions().contains(capturedSession)) {
                        return false;
                    }
                    return capturedSession.getRecords().stream().anyMatch(record -> record == after
                            && record.getSets().stream().map(TrainingSet::getRevision).toList()
                            .equals(revisionsAfter));
                };
                yield new ExecutionResult(message, undo, new LegacyChangeSet.Change("training",
                        "训练记录 " + exercise, undo, safe));
            }
            case "open_feature" -> new ExecutionResult(
                    handler.openFeature(text(data, "feature")), () -> { });
            default -> new ExecutionResult("拒绝执行未知操作", () -> { });
        };
    }

    /** 格式化动作列表（确认对话框正文）。 */
    public static String describeAll(List<AiAgentParser.Action> actions) {
        StringBuilder text = new StringBuilder();
        for (AiAgentParser.Action action : actions) {
            text.append("• ").append(describe(action)).append('\n');
        }
        return text.toString().trim();
    }

    private static String text(Map<String, Object> data, String key) {
        String value = SimpleJson.string(data, key);
        return value == null ? "" : value;
    }

    private static double number(Map<String, Object> data, String key, double fallback) {
        return SimpleJson.number(data, key, fallback);
    }

    private static LocalDate parseDate(String text) {
        try {
            return text == null || text.isBlank() ? LocalDate.now() : LocalDate.parse(text.trim());
        } catch (RuntimeException invalid) {
            return LocalDate.now();
        }
    }
}
